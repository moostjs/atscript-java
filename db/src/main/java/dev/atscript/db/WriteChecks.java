package dev.atscript.db;

import dev.atscript.AtDef.Kind;
import dev.atscript.AtNode;
import dev.atscript.Messages;
import dev.atscript.Undefined;
import dev.atscript.ValidatorOptions;
import dev.atscript.ValidatorPlugin;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the validator must know of a table: which fields the server fills in, what a patch may leave
 * out or send as an operator, and which related rows a client may write.
 */
final class WriteChecks implements ValidatorPlugin {
  /**
   * One validation, of the row at {@code at} in the request; {@code ambiguous} are the paths of
   * unions and tuples it went through. {@code depths} tells how deep in related rows a relation is,
   * null when nobody counts: when the row is itself inside another one.
   */
  record Pass(
      WriteMode mode,
      String at,
      Set<String> ambiguous,
      Map<String, Integer> depths,
      Set<String> left,
      boolean owned) {
    /**
     * @param left the fields that may be missing
     * @param owned whether each row gets its owner, so that it may be missing in rows inside others
     */
    Pass(WriteMode mode, String at, boolean outermost, Set<String> left, boolean owned) {
      this(mode, at, new HashSet<>(), outermost ? new HashMap<>() : null, left, owned);
    }
  }

  /** A path as the table it is in has it: that of a related row is not the one of the request. */
  private record Place(AtTable table, String path) {}

  private static final Pattern PLACE = Pattern.compile("\\d+");
  private static final Set<String> ARRAY_OPS =
      Set.of("$replace", "$insert", "$upsert", "$update", "$remove");
  private static final List<String> FULL_ITEMS = List.of("$replace", "$insert", "$upsert");
  private static final List<String> PART_ITEMS = List.of("$update", "$remove");
  private static final List<String> DEFAULTS =
      List.of(
          "db.default", "db.default.increment", "db.default.uuid", "db.default.now",
          "db.default.store");
  private static final Pattern INDEX = Pattern.compile("(^|\\.)\\d+(?=\\.|$)");
  private static final Pattern UPDATED_ITEM =
      Pattern.compile("^(.+?)\\.\\$update\\[\\d+\\]\\.(.+)$", Pattern.DOTALL);

  private static final Map<String, String> TEXTS = new HashMap<>();

  static {
    TEXTS.put(
        "GEO_POINT_SHAPE", "Expected a [lng, lat] tuple of two finite numbers (GeoJSON order)");
    TEXTS.put(
        "GEO_LONGITUDE_RANGE",
        "Longitude {value} out of range [-180, 180] (geo points are [lng, lat])");
    TEXTS.put(
        "GEO_LATITUDE_RANGE",
        "Latitude {value} out of range [-90, 90] (geo points are [lng, lat])");
    TEXTS.put(
        "FIELD_OP_ON_DERIVED",
        "Field operations ($inc/$dec/$mul) are not allowed on a @db.column.derived field — it is"
            + " computed from its @db.json source; patch the source leaf instead");
    TEXTS.put(
        "FIELD_OP_CONTEXT",
        "Field operations ($inc/$dec/$mul) are not supported inside @db.json fields, array items,"
            + " or nested objects without @db.patch.strategy \"merge\"");
    TEXTS.put(
        "ARRAY_OP_ON_JSON",
        "Array patch operators are not supported on a @db.json or @db.encrypted field — send the whole array");
    TEXTS.put(
        "FIELD_OP_NOT_NUMERIC",
        "Field operations ($inc/$dec/$mul) can only be applied to numeric fields");
    TEXTS.put(
        "FIELD_OP_NOT_FINITE", "Field operation operand must be a finite number, got {operand}");
    TEXTS.put(
        "FIELD_OP_NOT_INTEGER",
        "Field operation operand must be an integer for an integer field, got {operand}");
    TEXTS.put("VECTOR_LENGTH", "Expected a vector of {expected} numbers, got {actual}");
    TEXTS.put("NAV_NULL", "Cannot process null navigation property '{field}'");
    TEXTS.put(
        "NAV_STORE_WRITE",
        "Navigation property '{field}' is read from the store and cannot be written");
    TEXTS.put(
        "NAV_PATCH_PLAIN_VALUE",
        "Cannot patch {relation} relation '{field}' with a plain value — use patch operators ({"
            + " $insert, $remove, $replace, $update, $upsert })");
    TEXTS.put(
        "NAV_PATCH_NOT_ARRAY", "Cannot use patch operators on non-array relation '{field}'");
    TEXTS.put(
        "PATCH_UNKNOWN_OPERATOR",
        "Unknown patch operator(s): {operators}. Allowed: $replace, $insert, $upsert, $update,"
            + " $remove");
    TEXTS.put("PATCH_OPERAND_NOT_ARRAY", "{op} must be an array");
    TEXTS.put("PATCH_ITEM_NOT_OBJECT", "{op}[{index}]: expected object");
    TEXTS.put("PATCH_KEY_REQUIRED", "{op}[{index}]: key field '{field}' is required");
    TEXTS.put(
        "PATCH_FIELD_REQUIRED", "{op}[{index}]: field '{field}' is required (replace strategy)");
  }

  private final AtTable table;
  private final WriteLayout layout;
  private final Set<AtNode> members = Collections.newSetFromMap(new IdentityHashMap<>());
  private final Map<String, Boolean> belowUnion = new ConcurrentHashMap<>();

  WriteChecks(AtTable table) {
    this.table = table;
    this.layout = table.writes();
    findMembers(table.type(), Collections.newSetFromMap(new IdentityHashMap<>()));
  }

  /** The options rows of a mode are normalized and validated with. */
  ValidatorOptions options(WriteMode mode) {
    ValidatorOptions options =
        ValidatorOptions.DEFAULT
            .plugins(this)
            // (a relation given as null is a mistake, not a missing one)
            .replace((type, path) -> TypeShape.relation(type) ? type.required() : type);
    if (mode != WriteMode.PATCH) {
      return options;
    }
    return options.partialIf((type, path) -> partial(path));
  }

  /** Whether a patch may leave fields out of the object at a path. */
  boolean partial(String path) {
    return path.isEmpty() || layout.merge.contains(path) || table.relation(path) != null;
  }

  private void findMembers(AtNode type, Set<Object> seen) {
    if (type == null || !seen.add(type.type())) {
      return;
    }
    for (AtNode item : type.type().items()) {
      members.add(item);
      findMembers(item, seen);
    }
    findMembers(type.type().of(), seen);
    type.type().propNames().forEach(name -> findMembers(type.prop(name), seen));
    type.type().propPatterns().forEach(pattern -> findMembers(pattern.node(), seen));
  }

  @Override
  public Boolean check(Context context, AtNode type, Object value) {
    if (!(context.context() instanceof Pass pass)) {
      return null;
    }
    Kind kind = type.type().kind();
    if (kind == Kind.TUPLE || kind == Kind.UNION && TypeShape.soleMember(type) == null) {
      pass.ambiguous.add(schemaPath(context.path()));
    }
    boolean missing = value == Undefined.INSTANCE;
    if (missing
        && (pass.left.contains(context.path()) || pass.owned && ofOwner(context.path()))) {
      return true;
    }
    if (type.type().tags().contains("geoPoint") && !missing && value != null) {
      return point(context, value);
    }
    if (table.dialect().documents() && type.type().tags().contains("objectId")) {
      if (!missing && value != null) {
        return null;
      }
      // (MongoDB makes a key that is missing)
      if (pass.mode != WriteMode.PATCH && context.path().equals("_id")) {
        return true;
      }
    }
    if (value instanceof List<?> list
        && type.meta("db.search.vector") instanceof Map<?, ?> vector
        && vector.get("dimensions") instanceof Number size
        && list.size() != size.intValue()) {
      return fail(context, "VECTOR_LENGTH", Map.of("expected", size, "actual", list.size()));
    }
    if (TypeShape.relation(type)) {
      return relation(context, type, value, pass);
    }
    Map<String, Object> meta = type.metadata();
    if (pass.mode == WriteMode.INSERT && meta.containsKey("db.writable.update")) {
      return true;
    }
    if (missing && pass.mode != WriteMode.PATCH && !members.contains(type)) {
      if (filledIn(context, type, pass) || meta.containsKey("db.rel.FK")) {
        // (a replace must say which row it replaces)
        return pass.mode == WriteMode.REPLACE
                && meta.containsKey("meta.id")
                && context.path().indexOf('.') < 0
            ? null
            : true;
      }
    }
    return pass.mode == WriteMode.PATCH ? patch(context, type, value) : null;
  }

  // ── Fields the server fills in ────────────────────────────────────────────

  private boolean filledIn(Context context, AtNode type, Pass pass) {
    Map<String, Object> meta = type.metadata();
    if (meta.containsKey("db.column.version")
        || meta.containsKey("db.compute")
        || meta.containsKey("db.onUpdate.inc")
        || meta.containsKey("db.column.derived")
        || pass.mode == WriteMode.REPLACE && meta.containsKey("db.writable.create")) {
      return true;
    }
    boolean refers = type.refField() != null && !type.refField().isEmpty();
    AtNode sole = refers ? null : TypeShape.soleMember(type);
    Map<String, Object> base = sole == null ? Map.of() : sole.metadata();
    boolean filled =
        DEFAULTS.stream().anyMatch(key -> meta.containsKey(key) || base.containsKey(key))
            || pass.mode == WriteMode.REPLACE
                && (meta.containsKey("db.onUpdate.now") || base.containsKey("db.onUpdate.now"));
    // (nothing is filled in where the type of the value is open)
    return filled && !belowAmbiguous(pass, context.path()) && !belowUnion(context.path());
  }

  private static String schemaPath(String path) {
    return INDEX.matcher(path).replaceAll("$1*");
  }

  private static boolean belowAmbiguous(Pass pass, String path) {
    if (pass.ambiguous.isEmpty()) {
      return false;
    }
    String schema = schemaPath(path);
    for (int dot = schema.lastIndexOf('.'); dot > 0; dot = schema.lastIndexOf('.', dot - 1)) {
      if (pass.ambiguous.contains(schema.substring(0, dot))) {
        return true;
      }
    }
    return false;
  }

  private boolean belowUnion(String path) {
    return path.indexOf('.') >= 0
        && belowUnion.computeIfAbsent(schemaPath(path), this::findBelowUnion);
  }

  private boolean findBelowUnion(String schema) {
    AtNode type = table.type();
    for (String name : schema.split("\\.", -1)) {
      if (type.type().kind() == Kind.UNION) {
        type = TypeShape.soleMember(type);
        if (type == null) {
          return true;
        }
      }
      Kind kind = type.type().kind();
      if (kind == Kind.TUPLE) {
        return true;
      }
      type =
          kind == Kind.ARRAY
              ? name.equals("*") ? type.type().of() : null
              : kind == Kind.OBJECT ? type.prop(name) : null;
      if (type == null) {
        return false;
      }
    }
    return false;
  }

  // ── Points ────────────────────────────────────────────────────────────────

  private static boolean point(Context context, Object value) {
    if (!(value instanceof List<?> pair)
        || pair.size() != 2
        || !(pair.get(0) instanceof Number lng)
        || !(pair.get(1) instanceof Number lat)
        || !Double.isFinite(lng.doubleValue())
        || !Double.isFinite(lat.doubleValue())) {
      return fail(context, "GEO_POINT_SHAPE", Map.of());
    }
    if (Math.abs(lng.doubleValue()) > 180) {
      return fail(context, "GEO_LONGITUDE_RANGE", Map.of("value", lng));
    }
    if (Math.abs(lat.doubleValue()) > 90) {
      return fail(context, "GEO_LATITUDE_RANGE", Map.of("value", lat));
    }
    return true;
  }

  // ── Related rows ──────────────────────────────────────────────────────────

  /** The table a path belongs to, one relation after the other. */
  private Place place(String path) {
    AtTable at = table;
    String rest = path;
    for (AtTable.Relation next = at.relation(rest);
        next != null && rest.length() > next.name().length();
        next = at.relation(rest)) {
      rest = rest.substring(next.name().length() + 1);
      at = at.related(next);
    }
    return new Place(at, rest);
  }

  private Boolean relation(Context context, AtNode type, Object value, Pass pass) {
    if (value == Undefined.INSTANCE) {
      return true;
    }
    String path = context.path();
    String name = path.substring(path.lastIndexOf('.') + 1);
    Map<String, Object> field = Map.of("field", name);
    if (type.metadata().containsKey("db.rel.store")) {
      return fail(context, "NAV_STORE_WRITE", field);
    }
    if (value == null) {
      return fail(context, "NAV_NULL", field);
    }
    boolean to = type.metadata().containsKey("db.rel.to");
    boolean from = type.metadata().containsKey("db.rel.from");
    Integer depth = null;
    Map<Integer, Object> written = Map.of();
    if (pass.depths != null) {
      written = to || from ? written : writtenEntries(path, value, pass.mode);
      depth = depth(pass.depths, path, to || from || !written.isEmpty());
      if (depth != null && depth > layout.depth) {
        throw RequestException.tooDeep(pass.at + path, layout.depth, depth);
      }
    }
    if (to) {
      return null;
    }
    if (pass.mode == WriteMode.PATCH) {
      if (arrayOps(value)) {
        return type.type().kind() == Kind.ARRAY
            ? itemOps(context, type, Values.object(value), true)
            : fail(context, "NAV_PATCH_NOT_ARRAY", field);
      }
      return fail(
          context,
          "NAV_PATCH_PLAIN_VALUE",
          Map.of("relation", from ? "1:N" : "M:N", "field", name));
    }
    if (from || type.type().kind() == Kind.ARRAY && !(value instanceof List)) {
      return null;
    }
    // (the others only name a row there is: it is not changed)
    if (type.type().kind() == Kind.ARRAY && depth != null) {
      for (Map.Entry<Integer, Object> entry : written.entrySet()) {
        if (!context.validateAt(
            entry.getKey().toString(), type.type().of(), entry.getValue())) {
          return false;
        }
      }
    }
    return true;
  }

  /** The table a relation leads to, whatever rows its path goes through. */
  private AtTable related(String path) {
    AtTable at = table;
    AtTable.Relation relation = null;
    for (String name : path.split("\\.")) {
      relation = at.relationNamed(name);
      // (others are places in lists)
      at = relation == null ? at : at.related(relation);
    }
    return relation == null ? null : at;
  }

  /** Whether a field says whose the row is that it is in. */
  private boolean ofOwner(String path) {
    AtTable at = table;
    String field = "";
    for (String name : path.split("\\.")) {
      AtTable.Relation relation = field.isEmpty() ? at.relationNamed(name) : null;
      if (relation != null) {
        at = at.related(relation);
      } else if (!field.isEmpty() || !name.startsWith("$") && !PLACE.matcher(name).matches()) {
        // (others are places in lists, and what is to be done with those)
        field = field.isEmpty() ? name : field + "." + name;
      }
    }
    RowOwner.Ownership ownership = at.ownership();
    if (ownership == null || ownership.fields() == null) {
      return false;
    }
    for (RowOwner.Field one : ownership.fields()) {
      if (one.path().equals(field)) {
        return true;
      }
    }
    return false;
  }

  /** How many levels of written rows a relation is inside of; null below one that writes none. */
  private static Integer depth(Map<String, Integer> depths, String path, boolean counts) {
    Integer around = 0;
    for (int dot = path.lastIndexOf('.'); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      String outer = path.substring(0, dot);
      if (depths.containsKey(outer)) {
        around = depths.get(outer);
        break;
      }
    }
    Integer depth = counts && around != null ? around + 1 : null;
    depths.put(path, depth);
    return depth;
  }

  /** The entries of an M:N relation that are more than a link to a row there is, by their place. */
  private Map<Integer, Object> writtenEntries(String path, Object value, WriteMode mode) {
    AtTable target = related(path);
    List<String> keys = target == null || target.view() ? List.of() : target.primaryKey();
    Map<String, Object> lists =
        value instanceof List
            ? Map.of(mode == WriteMode.INSERT ? "$insert" : "$replace", value)
            : mode == WriteMode.PATCH && arrayOps(value) ? Values.object(value) : Map.of();
    Map<Integer, Object> out = new LinkedHashMap<>();
    lists.forEach(
        (op, entries) -> {
          for (int i = 0; entries instanceof List<?> list && i < list.size(); i++) {
            if (!(list.get(i) instanceof Map<?, ?> entry)
                || RelatedEntries.linked(op, entry, keys) != null) {
              out.put(i, list.get(i));
            }
          }
        });
    return out;
  }

  // ── Patches ───────────────────────────────────────────────────────────────

  private Boolean patch(Context context, AtNode type, Object value) {
    String path = context.path();
    if (value == Undefined.INSTANCE) {
      // (a client that replaces an object cannot know its write-only fields: they stay)
      return !type.optional() && keptSecret(path) ? true : null;
    }
    Values.FieldOp op = Values.fieldOp(value);
    if (op != null) {
      return fieldOp(context, type, op, value);
    }
    if (type.type().kind() == Kind.ARRAY) {
      Place at = place(path);
      if (!at.table.exists(at.path)) {
        return null;
      }
      // (a JSON column is written whole, with all that is in it)
      if (type.metadata().containsKey("db.json") || at.table.columnAround(at.path) != null) {
        return holdsArrayOp(value) ? (Boolean) fail(context, "ARRAY_OP_ON_JSON", Map.of()) : null;
      }
      WriteLayout layout = at.table.writes();
      if (layout.arrays.contains(at.path)) {
        return arrayPatch(context, type, value, layout.merge.contains(at.path));
      }
    }
    return null;
  }

  private boolean fieldOp(Context context, AtNode type, Values.FieldOp op, Object value) {
    if (type.metadata().containsKey("db.column.derived")) {
      return fail(context, "FIELD_OP_ON_DERIVED", Map.of());
    }
    String path = context.path();
    boolean allowed = !type.metadata().containsKey("db.json");
    boolean own = table.relation(path) == null;
    for (int dot = path.lastIndexOf('.'); own && dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      allowed &= layout.merge.contains(path.substring(0, dot));
    }
    if (!allowed) {
      return fail(context, "FIELD_OP_CONTEXT", Map.of());
    }
    if (type.type().kind() != Kind.FINAL || !"number".equals(type.type().designType())) {
      return fail(context, "FIELD_OP_NOT_NUMERIC", Map.of());
    }
    if (!Double.isFinite(op.operand())) {
      return fail(
          context,
          "FIELD_OP_NOT_FINITE",
          Map.of("operand", op.operand() > 0 ? "Infinity" : "-Infinity"));
    }
    if (type.metadata().containsKey("expect.int") && op.operand() != Math.rint(op.operand())) {
      return fail(context, "FIELD_OP_NOT_INTEGER", Map.of("operand", Numbers.number(op.operand())));
    }
    // (this one stores 0 in every row; other results are checked with the stored value)
    return !op.multiply() || op.operand() != 0 || context.validate(type, 0L);
  }

  private boolean keptSecret(String path) {
    Place at = place(path);
    Matcher item = UPDATED_ITEM.matcher(at.path);
    if (!item.find()) {
      return TypeShape.writeOnly(at.table.type()).contains(at.path);
    }
    AtNode array = type(at.table, item.group(1));
    return array != null
        && array.type().kind() == Kind.ARRAY
        && TypeShape.writeOnly(array.type().of()).contains(item.group(2));
  }

  /** The type of a column or a relation. */
  private static AtNode type(AtTable table, String path) {
    AtColumn column = table.columns().get(path);
    return column != null
        ? column.type()
        : table.relationNamed(path) != null ? table.type().prop(path) : null;
  }

  /** Whether a value is an object of array operators and nothing else. */
  static boolean arrayOps(Object value) {
    return value instanceof Map<?, ?> map
        && !map.isEmpty()
        && map.keySet().stream().allMatch(ARRAY_OPS::contains);
  }

  private static boolean holdsArrayOp(Object value) {
    return value instanceof Map<?, ?> map && map.keySet().stream().anyMatch(ARRAY_OPS::contains);
  }

  private Boolean arrayPatch(Context context, AtNode type, Object value, boolean merge) {
    if (!arrayOps(value)) {
      if (!holdsArrayOp(value)) {
        return null;
      }
      List<String> unknown =
          Values.object(value).keySet().stream().filter(key -> !ARRAY_OPS.contains(key)).toList();
      return fail(context, "PATCH_UNKNOWN_OPERATOR", Map.of("operators", unknown));
    }
    return itemOps(context, type, Values.object(value), merge);
  }

  private static boolean itemOps(
      Context context, AtNode type, Map<String, Object> ops, boolean merge) {
    for (String op : FULL_ITEMS) {
      if (ops.containsKey(op) && !context.validate(type, ops.get(op))) {
        return false;
      }
    }
    for (String op : PART_ITEMS) {
      if (ops.containsKey(op) && !partialItems(context, type, ops.get(op), op, merge)) {
        return false;
      }
    }
    return true;
  }

  private static boolean partialItems(
      Context context, AtNode array, Object value, String op, boolean merge) {
    if (!(value instanceof List<?> items)) {
      return fail(context, "PATCH_OPERAND_NOT_ARRAY", Map.of("op", op));
    }
    AtNode of = array.type().of();
    if (of.type().kind() != Kind.OBJECT) {
      for (int i = 0; i < items.size(); i++) {
        if (!context.validateAt(op + "[" + i + "]", of, items.get(i))) {
          return false;
        }
      }
      return true;
    }
    List<String> keys = TypeShape.itemKeys(array);
    for (int i = 0; i < items.size(); i++) {
      if (!(items.get(i) instanceof Map<?, ?> item)) {
        return fail(context, "PATCH_ITEM_NOT_OBJECT", at(op, i, null));
      }
      for (String key : keys) {
        if (item.get(key) == null) {
          return fail(context, "PATCH_KEY_REQUIRED", at(op, i, key));
        }
      }
      Map<String, Object> known = new LinkedHashMap<>();
      item.forEach(
          (name, given) -> {
            if (of.prop((String) name) != null) {
              known.put((String) name, given);
            }
          });
      if (!known.isEmpty()
          && !context.validateAt(op + "[" + i + "]", of.only(known.keySet()), known)) {
        return false;
      }
      if (op.equals("$update") && !merge) {
        Set<String> secrets = TypeShape.writeOnly(of);
        for (String name : of.type().propNames()) {
          AtNode prop = of.prop(name);
          if (!prop.optional()
              && !secrets.contains(name)
              && !"phantom".equals(prop.type().designType())
              && !keys.contains(name)
              && !item.containsKey(name)) {
            return fail(context, "PATCH_FIELD_REQUIRED", at(op, i, name));
          }
        }
      }
    }
    return true;
  }

  private static Map<String, Object> at(String op, int index, String field) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("op", op);
    out.put("index", index);
    if (field != null) {
      out.put("field", field);
    }
    return out;
  }

  private static boolean fail(Context context, String code, Map<String, Object> params) {
    context.error(Messages.format(TEXTS.get(code), params), null, code, params, null);
    return false;
  }
}
