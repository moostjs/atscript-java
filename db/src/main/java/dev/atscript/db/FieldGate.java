package dev.atscript.db;

import static java.util.stream.Collectors.joining;

import dev.atscript.query.Filters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Checks each field a request names against what the table allows in that place. {@code /meta} is made
 * from the same facts, so a client that follows it is never refused.
 */
final class FieldGate {
  /** The places a field can be named in: its name for programs, and in sentences. */
  private enum Place {
    FILTER("filter", "Filtering on", "filter", "a filter"),
    SORT("sort", "Sorting on", "sort by", "$sort"),
    SELECT("select", "Selecting", "select", null),
    GROUP("groupBy", "Grouping by", "group by", "$groupBy"),
    HAVING("having", "Filtering ($having) on", "filter ($having) on", "$having"),
    TOTAL("aggregate", "Aggregating over", "aggregate over", "an aggregate"),
    BUCKET("bucket", "Bucketing", "bucket", "a calendar bucket");

    final String code;
    final String doing;
    final String verb;
    final String where;

    Place(String code, String doing, String verb, String where) {
      this.code = code;
      this.doing = doing;
      this.verb = verb;
      this.where = where;
    }
  }

  private static final int SHOWN_LEAVES = 5;

  /** How many conditions on related rows may be inside each other, and in one request. */
  private static final int MAX_DEPTH = 3;
  private static final int MAX_CONDITIONS = 8;

  /**
   * Where a filter is in a request.
   *
   * @param prefix the path of the related rows it is about, with a dot after it, or an empty text
   * @param depth how many conditions on related rows it is inside of
   * @param conditions counts those of the request
   */
  record At(String prefix, int depth, int[] conditions) {
    static At root() {
      return new At("", 0, new int[1]);
    }

    /** The filter of an entry of {@code $with}. */
    At with(String path) {
      return new At(path + ".", 0, conditions);
    }
  }

  private final AtTable table;
  private final boolean manualFilters;

  private final Set<String> secrets;

  FieldGate(AtTable table) {
    this.table = table;
    this.manualFilters = "manual".equals(table.type().meta("db.table.filterable"));
    this.secrets = table.writeOnly();
  }

  void select(String path, ReadRules rules) {
    check(path, Place.SELECT, null, At.root(), rules);
  }

  /** A field the application reads for a request. */
  void read(String path, ReadRules rules) {
    select(path, rules);
    if (table.host().has(path)) {
      throw RequestException.unknownField(path);
    }
    if (writeOnly(path)) {
      throw RequestException.badRequest(
          path,
          "Field \"" + path + "\" is @db.writeOnly and cannot be selected",
          "FIELD_WRITE_ONLY",
          Map.of("field", path, "op", "select"));
    }
  }

  /** A field that is shown of groups. */
  void column(String path, ReadRules rules) {
    select(path, rules);
    if (table.host().has(path)) {
      throw hostComputed(path, "groupedSelect", "a grouped $select");
    }
  }

  void sort(String path, ReadRules rules) {
    check(path, Place.SORT, null, At.root(), rules);
  }

  /** A field groups of rows are to share. */
  void group(String path, ReadRules rules) {
    check(path, Place.GROUP, null, At.root(), rules);
  }

  /** A field a function reads: {@code sum(amount)}. */
  void total(String path, ReadRules rules) {
    check(path, Place.TOTAL, null, At.root(), rules);
  }

  /** A time that is grouped by day, week, … */
  void bucket(String path, ReadRules rules) {
    check(path, Place.BUCKET, null, At.root(), rules);
  }

  /** A field of a group in a condition on groups. */
  void having(String path, ReadRules rules) {
    check(path, Place.HAVING, null, At.root(), rules);
  }

  /** Refuses to group or sum up by what is never read back. */
  void open(String path, ReadRules rules) {
    if (writeOnly(path) && table.visible(path, rules)) {
      throw refused(
          path,
          Place.TOTAL,
          "FIELD_WRITE_ONLY",
          "Field \"" + path + "\" is @db.writeOnly and cannot be aggregated",
          null);
    }
  }

  /** Refuses to group or sum up by a value with something in it the request may not see. */
  void whole(String path, ReadRules rules) {
    if (holdsSecret(path)
        || rules != ReadRules.ALL
            && table.inside().stream()
                .anyMatch(inner -> inner.startsWith(path + ".") && !table.visible(inner, rules))) {
      throw RequestException.badRequest(
          path,
          "Field \"" + path + "\" cannot be aggregated",
          "FIELD_NOT_PERMITTED",
          Map.of("field", path, "op", "aggregate"));
    }
  }

  /** Refuses fields of related rows that do not exist or that the rules hide. */
  void insights(Map<String, Set<String>> insights, ReadRules rules) {
    insights.forEach(
        (path, ops) -> {
          if (ops.stream().anyMatch(Filters::isRelationOp)) {
            known(path, rules);
          }
        });
    for (String path : insights.keySet()) {
      if (path.startsWith("$") || path.indexOf('.') > 0 && table.relation(path) != null) {
        known(path, rules);
      }
    }
  }

  private void known(String path, ReadRules rules) {
    if (!exists(path, rules)) {
      throw RequestException.unknownField(path);
    }
  }

  /** Every field of a filter, in the order the client wrote them, and of the filters inside it. */
  void filter(Map<?, ?> filter, At at, ReadRules rules) {
    checkLogic(filter);
    eachField(
        filter,
        (path, value) -> {
          if (Filters.hasRelationOp(value)) {
            relation(path, (Map<?, ?>) value, at, rules);
          } else {
            check(path, Place.FILTER, value, at, rules);
          }
        });
  }

  /** The conditions on rows related to those {@code $with} loads. */
  void conditions(Map<?, ?> filter, At at, ReadRules rules) {
    eachField(
        filter,
        (path, value) -> {
          if (Filters.hasRelationOp(value)) {
            relation(path, (Map<?, ?>) value, at, rules);
          }
        });
  }

  /**
   * Refuses a filter of the application that names what there is not: a database may take it for one
   * that all rows meet. What is only closed to clients is open here.
   */
  void own(Map<?, ?> filter) {
    names(filter);
    values(filter);
  }

  private void names(Map<?, ?> filter) {
    checkLogic(filter);
    eachField(
        filter,
        (path, value) -> {
          AtTable.Relation relation = table.relation(path);
          if (relation != null && relation.name().equals(path) && Filters.hasRelationOp(value)) {
            FieldGate target = table.related(relation).gate();
            try {
              ((Map<?, ?>) value).values().forEach(operand -> target.names((Map<?, ?>) operand));
            } catch (RequestException e) {
              throw e.inside(path);
            }
          } else if (table.host().has(path)
              || !table.columns().containsKey(path) && !table.objects().containsKey(path)) {
            check(path, Place.FILTER, value, At.root(), ReadRules.ALL);
          }
        });
  }

  /**
   * {@link #own} for a condition of the rules. A wrong name in it is a fault of the server; a wrong
   * value may be one of the request it is made from.
   *
   * @return the condition with JSON values only
   */
  Map<String, Object> scope(Map<String, Object> given) {
    Map<String, Object> scope = JavaValues.filter(table, given);
    try {
      names(scope);
    } catch (RequestException e) {
      throw new IllegalArgumentException(
          "The rules for " + table.name() + " have a wrong condition: " + e.getMessage(), e);
    }
    values(scope);
    return scope;
  }

  /** The condition of the rules for the rows of this table, checked; null for none. */
  Map<String, Object> scope(ReadRules rules) {
    Map<String, Object> scope = rules.scope();
    return scope == null ? null : scope(scope);
  }

  static void checkLogic(Map<?, ?> filter) {
    String unknown = unknownLogic(filter);
    if (unknown != null) {
      throw RequestException.invalidQuery(
          unknown, "Unsupported filter operator \"" + unknown + "\" — use $and, $or or $not");
    }
  }

  interface EntryVisitor {
    void entry(String path, Object value);
  }

  /** Calls {@code visit} for each {@code {path: value}} of a filter, through its logic. */
  static void eachField(Object filter, EntryVisitor visit) {
    if (!(filter instanceof Map<?, ?> node)) {
      return;
    }
    for (Map.Entry<?, ?> entry : node.entrySet()) {
      String key = (String) entry.getKey();
      if (key.equals("$not")) {
        eachField(entry.getValue(), visit);
      } else if (Filters.isLogicalKey(key)) {
        if (entry.getValue() instanceof List<?> children) {
          children.forEach(child -> eachField(child, visit));
        }
      } else {
        visit.entry(key, entry.getValue());
      }
    }
  }

  private static String unknownLogic(Map<?, ?> filter) {
    String[] found = new String[1];
    eachField(
        filter,
        (key, value) -> {
          if (found[0] == null && key.startsWith("$")) {
            found[0] = key;
          }
        });
    return found[0];
  }

  // ── One field ─────────────────────────────────────────────────────────────

  /** {@code local} is the path from this table; messages name the one from that of the request. */
  private void check(String local, Place place, Object value, At at, ReadRules rules) {
    String path = at.prefix + local;
    if (!exists(local, rules)) {
      throw RequestException.unknownField(path);
    }
    if (table.host().has(local)) {
      if (place != Place.SELECT) {
        throw hostComputed(path, place.code, place.where);
      }
      return;
    }
    AtColumn sealed = table.sealedAround(local);
    if (sealed != null) {
      String parent = at.prefix + sealed.path();
      throw refused(
          path,
          place,
          "FIELD_ENCRYPTED",
          place == Place.SELECT
              ? "\"" + path + "\" is inside encrypted field \"" + parent
                  + "\" — select the encrypted parent \"" + parent + "\" instead."
              : "Cannot " + place.verb + " encrypted field \"" + path + "\"",
          null);
    }
    AtColumn column = table.columns().get(local);
    if (column != null) {
      if (place != Place.SELECT) {
        column(column, path, place, value);
      }
      return;
    }
    if (table.relation(local) != null) {
      throw refused(path, place, "NAVIGATION_PATH", navigation(path, local, place, at), null);
    }
    if (table.objects().containsKey(local)) {
      object(local, path, place, value, at, rules);
      return;
    }
    AtColumn around = table.columnAround(local);
    if (around == null) {
      throw RequestException.unknownField(path);
    }
    String parent = at.prefix + around.path();
    throw refused(
        path,
        place,
        "FIELD_IN_JSON",
        "\"" + path + "\" is inside JSON-stored column \"" + parent + "\" — this adapter cannot "
            + place.verb + " JSON paths; select \"" + parent
            + "\" and read the value client-side.",
        parent);
  }

  private static RequestException hostComputed(String path, String op, String where) {
    return RequestException.badRequest(
        path,
        "Field \"" + path + "\" is computed by the host after the read and cannot be used in " + where,
        "FIELD_HOST_COMPUTED",
        Map.of("field", path, "op", op));
  }

  private boolean exists(String path, ReadRules rules) {
    return table.exists(path) && table.visible(path, rules);
  }

  private void column(AtColumn column, String path, Place place, Object value) {
    String reason =
        switch (place) {
          case SORT -> sortProblem(column);
          case FILTER -> filterProblem(column, onlyExists(value));
          case GROUP -> groupProblem(column);
          case BUCKET -> bucketProblem(column);
          default -> storedProblem(column);
        };
    if (reason != null) {
      throw refused(
          path,
          place,
          column.writeOnly()
              ? "FIELD_WRITE_ONLY"
              : column.encrypted() ? "FIELD_ENCRYPTED" : "FIELD_NOT_PERMITTED",
          place.doing + " field \"" + path + "\" is not permitted — " + reason,
          null);
    }
  }

  private String sortProblem(AtColumn column) {
    if (column.sortable()) {
      return null;
    }
    return sealedProblem(column) != null
        ? sealedProblem(column)
        : column.comparable()
            ? "add @db.column.sortable to enable."
            : "adapter cannot sort on this storage type.";
  }

  private String filterProblem(AtColumn column, boolean onlyExists) {
    if (column.filterable() || onlyExists && !column.filterOps().isEmpty()) {
      return null;
    }
    if (sealedProblem(column) != null) {
      return sealedProblem(column);
    }
    if (column.storage() != AtColumn.Storage.JSON || onlyExists && manualFilters) {
      return "add @db.column.filterable to enable.";
    }
    return "adapter cannot filter on this storage type"
        + (column.filterOps().isEmpty()
            ? "."
            : " (accepted operators: " + String.join(", ", column.filterOps()) + ").");
  }

  /** Whether the database can compare the values, whatever clients may filter by. */
  private static String storedProblem(AtColumn column) {
    return sealedProblem(column) != null
        ? sealedProblem(column)
        : column.storage() == AtColumn.Storage.JSON
            ? "adapter cannot filter on this storage type."
            : null;
  }

  private String groupProblem(AtColumn column) {
    if (sealedProblem(column) == null && column.sealed()) {
      return "it holds a sealed field.";
    }
    return storedProblem(column) != null ? storedProblem(column) : roleProblem(column);
  }

  private String bucketProblem(AtColumn column) {
    if (sealedProblem(column) != null) {
      return sealedProblem(column);
    }
    if (column.within()) {
      return "inside JSON-stored column \"" + table.columnAround(column.path()).path() + "\".";
    }
    return column.time() ? roleProblem(column) : "not a timestamp field (declare it number.timestamp).";
  }

  private String roleProblem(AtColumn column) {
    return table.strict() && !column.dimension() ? "not a dimension." : null;
  }

  boolean groupable(AtColumn column) {
    return groupProblem(column) == null;
  }

  boolean bucketable(AtColumn column) {
    return bucketProblem(column) == null;
  }

  /** Whether an expression may count with the values. */
  static boolean numeric(AtColumn column) {
    return storedProblem(column) == null && column.operand();
  }

  private static String sealedProblem(AtColumn column) {
    return column.writeOnly()
        ? "field is @db.writeOnly."
        : column.encrypted()
            ? "field is @db.encrypted (ciphertext cannot be compared or ordered)."
            : null;
  }

  private static boolean onlyExists(Object value) {
    return value instanceof Map<?, ?> ops && ops.size() == 1 && ops.containsKey("$exists");
  }

  /** An object kept as columns can be selected, and tested for null through its columns. */
  private void object(
      String local, String path, Place place, Object value, At at, ReadRules rules) {
    if (place == Place.SELECT) {
      return;
    }
    List<AtColumn> leaves = table.below(local);
    List<String> visible =
        leaves.stream().map(AtColumn::path).filter(leaf -> exists(leaf, rules)).toList();
    if (visible.isEmpty() && !leaves.isEmpty()) {
      throw RequestException.unknownField(path);
    }
    if (place == Place.FILTER
        && isNullTest(value)
        && !leaves.isEmpty()
        && leaves.stream().noneMatch(AtColumn::within)
        && visible.size() == leaves.size()
        && leaves.stream().allMatch(leaf -> filterProblem(leaf, true) == null)) {
      return;
    }
    String shown =
        visible.stream().limit(SHOWN_LEAVES).map(leaf -> at.prefix + leaf).collect(joining(", "));
    throw refused(
        path,
        place,
        "FIELD_NESTED_OBJECT",
        "\"" + path + "\" is a nested object — filter or sort on one of its leaves ("
            + (leaves.isEmpty() ? "no leaf fields" : shown)
            + (visible.size() > SHOWN_LEAVES ? ", …)" : ")"),
        null);
  }

  /** Whether a condition only asks if there is a value. */
  static boolean isNullTest(Object value) {
    return value == null
        || value instanceof Map<?, ?> ops
            && !ops.isEmpty()
            && ops.entrySet().stream()
                .allMatch(
                    op ->
                        "$exists".equals(op.getKey())
                            ? op.getValue() instanceof Boolean
                            : ("$eq".equals(op.getKey()) || "$ne".equals(op.getKey()))
                                && op.getValue() == null);
  }

  /** A condition on the related rows, {@code {$some: {…}}}. */
  private void relation(String local, Map<?, ?> ops, At at, ReadRules rules) {
    String path = at.prefix + local;
    if (!exists(local, rules)) {
      throw RequestException.unknownField(path);
    }
    AtTable.Relation relation = table.relationNamed(local);
    if (relation == null) {
      throw notRelation(local, path);
    }
    if (!relation.filterable()) {
      throw RequestException.badRequest(
          path,
          "Filtering by related \"" + path
              + "\" rows is not permitted — add @db.rel.filterable to enable.",
          "RELATION_NOT_FILTERABLE",
          Map.of("relation", path));
    }
    if (at.depth == MAX_DEPTH) {
      throw RequestException.invalidQuery(
          path,
          "Relational predicates nest at most " + MAX_DEPTH + " levels deep (\"" + path + "\")");
    }
    if (++at.conditions[0] > MAX_CONDITIONS) {
      throw RequestException.invalidQuery(
          path, "At most " + MAX_CONDITIONS + " relational predicates per query");
    }
    FieldGate target = table.related(relation).gate();
    At inside = new At(path + ".", at.depth + 1, at.conditions);
    for (Object operand : ops.values()) {
      if (operand instanceof Map<?, ?> filter) {
        target.filter(filter, inside, rules.related(local));
      }
    }
  }

  private RequestException notRelation(String local, String path) {
    AtTable.Relation around = table.relation(local);
    if (around != null) {
      String rest = local.substring(around.name().length() + 1);
      return refused(
          path,
          Place.FILTER,
          "NAVIGATION_PATH",
          "\"" + path + "\" is a navigation path — nest the predicates, one relation per level: "
              + around.name() + "=$some(" + rest + "=$some(…))",
          null);
    }
    return RequestException.badRequest(path, onlyRelations(path), "NOT_A_RELATION", Map.of("field", path));
  }

  private static String onlyRelations(String path) {
    return "\"$some\" / \"$none\" are only valid on a navigation relation — \"" + path
        + "\" is not one";
  }

  private String navigation(String path, String local, Place place, At at) {
    String name = table.relation(local).name();
    String hint = " to filter by related rows (requires @db.rel.filterable)";
    if (name.equals(local)) {
      String text = "\"" + path + "\" is a navigation property — use ";
      String load = "$with=" + path + " to load it";
      return place != Place.FILTER
          ? text + load
          : text + local + "=$some(…)" + hint + (at.prefix.isEmpty() ? ", or " + load : "");
    }
    String text = "\"" + path + "\" is a navigation path — use ";
    String rest = local.substring(name.length() + 1);
    String load =
        "$with=" + name + "(...) to filter or select fields of the related rows (e.g. $with=" + name
            + "($select=" + rest + "))";
    return place != Place.FILTER
        ? text + load
        : text + name + "=$some(" + rest + "=…)" + hint
            + (at.prefix.isEmpty() ? ", or " + load : "");
  }

  // ── Related rows ──────────────────────────────────────────────────────────

  /**
   * Refuses what the table cannot do in a query on related rows. What it allows clients to filter and
   * sort by is for its own rows.
   */
  void related(Map<?, ?> filter, Map<String, Object> controls, ReadRules rules) {
    checkLogic(filter);
    encrypted(filter);
    if (controls.get("$sort") instanceof Map<?, ?> keys) {
      keys.keySet().forEach(path -> encrypted((String) path, Place.SORT));
    }
    eachField(
        filter,
        (path, value) -> {
          if (!Filters.hasRelationOp(value)) {
            part(path, Place.FILTER, value);
          }
        });
    for (String control : List.of("$sort", "$nulls")) {
      if (controls.get(control) instanceof Map<?, ?> keys) {
        keys.keySet().forEach(path -> part((String) path, Place.SORT, null));
      }
    }
    Object select = controls.get("$select");
    boolean excludes = select instanceof Map<?, ?> flags && flags.containsValue(0L);
    Iterable<?> paths =
        select instanceof Map<?, ?> flags
            ? flags.keySet()
            : select instanceof List<?> list ? list : List.of();
    for (Object path : paths) {
      // (where rules name the fields there are, a relation is none of them; a document database
      // leaves out a sealed object of which a part is left out)
      if (!unread((String) path, excludes)
          && !(excludes
              && table.dialect().documents()
              && table.sealedAround((String) path) != null)
          && !(rules.namesFields() && table.relation((String) path) != null)) {
        part((String) path, Place.SELECT, null);
      }
    }
    values(filter);
  }

  /** Refuses to compare with a sealed value: the database cannot, it would just find nothing. */
  private void encrypted(Map<?, ?> filter) {
    if (table.sealed()) {
      eachField(
          filter,
          (path, value) -> {
            if (!Filters.hasRelationOp(value)) {
              encrypted(path, Place.FILTER);
            }
          });
    }
  }

  private void encrypted(String path, Place place) {
    AtColumn column = table.columns().get(path);
    AtColumn around = column == null ? table.columnAround(path) : column;
    if (around != null && around.encrypted()) {
      boolean sort = place == Place.SORT;
      throw RequestException.sealing(
          path,
          "Cannot " + (sort ? "sort by" : "filter on") + " encrypted field \"" + path + "\"",
          sort ? "ENC_FIELD_SORT" : "ENC_FIELD_FILTER");
    }
  }

  private void part(String path, Place place, Object value) {
    String cannot =
        "Cannot " + place.verb + (place == Place.FILTER ? " on" : "") + " \"" + path + "\" — ";
    AtTable.Relation relation = table.relation(path);
    if (relation != null) {
      String name = relation.name();
      String rest = name.equals(path) ? "…" : "{ " + path.substring(name.length() + 1) + ": … }";
      throw badPart(
          path,
          place,
          cannot + "navigation path"
              + (place == Place.FILTER ? "; use { " + name + ": { $some: " + rest + " } }" : ""),
          "NAVIGATION_PATH",
          null);
    }
    AtColumn sealed = table.sealedAround(path);
    if (sealed != null) {
      throw badPart(
          path,
          place,
          "Cannot select \"" + path + "\" — inside encrypted field \"" + sealed.path()
              + "\"; select \"" + sealed.path() + "\" instead",
          "FIELD_ENCRYPTED",
          null);
    }
    AtColumn column = table.columns().get(path);
    if (column != null) {
      String problem = place == Place.SELECT ? null : storageProblem(column, place, value);
      if (problem != null) {
        throw badPart(path, place, cannot + problem, "FIELD_NOT_PERMITTED", null);
      }
      return;
    }
    if (table.objects().containsKey(path)) {
      if (place == Place.SELECT
          || place == Place.FILTER
              && isNullTest(value)
              && table.below(path).stream().noneMatch(AtColumn::within)) {
        return;
      }
      throw badPart(
          path,
          place,
          cannot + "nested object; use one of its leaf fields",
          "FIELD_NESTED_OBJECT",
          null);
    }
    AtColumn around = table.columnAround(path);
    if (around == null) {
      throw RequestException.invalidPart(
          path, "Unknown field \"" + path + "\"", "UNKNOWN_FIELD", Map.of("field", path));
    }
    throw badPart(
        path,
        place,
        cannot + "inside JSON-stored column \"" + around.path() + "\"",
        "FIELD_IN_JSON",
        around.path());
  }

  private static String storageProblem(AtColumn column, Place place, Object value) {
    if (place == Place.SORT) {
      return column.comparable() ? null : "adapter cannot sort on this storage type";
    }
    return column.storage() != AtColumn.Storage.JSON || onlyExists(value)
        ? null
        : "adapter cannot filter on this storage type (accepted operators: "
            + String.join(", ", column.storedOps()) + ")";
  }

  private static RequestException badPart(
      String path, Place place, String message, String code, String column) {
    return RequestException.invalidPart(path, message, code, params(path, place, column));
  }

  /** Whether selecting a path changes nothing, as it is never read, or excluding it does not. */
  private boolean unread(String path, boolean excluded) {
    AtColumn around = table.columnAround(path);
    return excluded ? around != null && around.sealed() : writeOnly(path);
  }

  /** Whether a path is that of a field that is never read back, or is inside one. */
  boolean writeOnly(String path) {
    if (secrets.isEmpty()) {
      return false;
    }
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (secrets.contains(path.substring(0, dot))) {
        return true;
      }
    }
    return secrets.contains(path);
  }

  /** Refuses an excerpt of what is never read back. */
  void excerpt(String path) {
    if (writeOnly(path)) {
      throw RequestException.badRequest(
          path,
          "Field \"" + path + "\" is @db.writeOnly and cannot be snippeted",
          "FIELD_WRITE_ONLY",
          Map.of("field", path, "op", "snippet"));
    }
  }

  /** Whether a field inside the one at {@code path} is never read back. */
  boolean holdsSecret(String path) {
    return secrets.stream().anyMatch(secret -> secret.startsWith(path + "."));
  }

  /** Refuses to filter or sort related rows by what is never read back: the answer would tell it. */
  void sealed(Map<?, ?> filter, Map<String, Object> controls, At at) {
    eachField(filter, (path, value) -> sealed(path, Place.FILTER, at));
    for (String control : List.of("$sort", "$nulls")) {
      if (controls.get(control) instanceof Map<?, ?> keys) {
        keys.keySet().forEach(path -> sealed((String) path, Place.SORT, at));
      }
    }
  }

  /** Refuses to compare or sort related rows by an object as a whole, as in the query around it. */
  void objects(Map<?, ?> filter, Map<String, Object> controls, At at, ReadRules rules) {
    if (table.objects().isEmpty()) {
      return;
    }
    eachField(
        filter,
        (path, value) -> {
          if (!Filters.hasRelationOp(value)) {
            whole(path, Place.FILTER, value, at, rules);
          }
        });
    for (String control : List.of("$sort", "$nulls")) {
      if (controls.get(control) instanceof Map<?, ?> keys) {
        keys.keySet().forEach(path -> whole((String) path, Place.SORT, null, at, rules));
      }
    }
  }

  private void whole(String local, Place place, Object value, At at, ReadRules rules) {
    if (table.objects().containsKey(local)) {
      check(local, place, value, at, rules);
    }
  }

  private void sealed(String local, Place place, At at) {
    if (writeOnly(local)) {
      String path = at.prefix + local;
      throw refused(
          path,
          place,
          "FIELD_WRITE_ONLY",
          place.doing + " field \"" + path + "\" is not permitted — field is @db.writeOnly.",
          null);
    }
  }

  // ── Values ────────────────────────────────────────────────────────────────

  /** Refuses values the fields cannot have, first those in conditions on related rows. */
  void values(Map<?, ?> filter) {
    values(filter, null);
  }

  /**
   * {@link #values(Map)}, refusing before that conditions on related rows that belong to an owner who
   * is not known.
   *
   * @param owner whose rows may be asked about, or null where that is checked elsewhere
   */
  void values(Map<?, ?> filter, Supplier<RowOwner> owner) {
    encrypted(filter);
    eachField(
        filter,
        (path, value) -> {
          if (Filters.hasRelationOp(value)) {
            FieldGate target = table.related(table.relationNamed(path)).gate();
            if (owner != null) {
              RowOwner.held(target.table, owner);
            }
            try {
              ((Map<?, ?>) value)
                  .values()
                  .forEach(operand -> target.values((Map<?, ?>) operand, owner));
            } catch (RequestException e) {
              throw e.inside(path);
            }
          }
        });
    eachField(
        filter,
        (path, value) -> {
          AtColumn column = table.columns().get(path);
          if (column != null) {
            column.kinds().check(path, value);
          }
        });
  }

  private static RequestException refused(
      String path, Place place, String code, String message, String column) {
    return RequestException.badRequest(path, message, code, params(path, place, column));
  }

  private static Map<String, Object> params(String path, Place place, String column) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("field", path);
    params.put("op", place.code);
    if (column != null) {
      params.put("column", column);
    }
    return params;
  }
}
