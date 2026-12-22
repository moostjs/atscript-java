package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.Normalizer;
import dev.atscript.Undefined;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.Validator;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Answers the write requests of a table: POST inserts, PUT replaces, PATCH updates and DELETE
 * removes rows. Takes bodies as plain JSON values.
 *
 * <p>Every method throws {@link RequestException} for a request that is refused and {@link
 * ValidationException} for a row that does not match its type. Nothing is stored then.
 */
public final class TableWriter {
  private record Rule(Validator validator, PatchNormalizer patches) {}

  /** One row on its way to the database. */
  private static final class Item {
    /** Where errors find it: {@code [2].} in a list. */
    String at = "";
    Map<String, Object> row;
    /** The version the client read, or null. */
    Object expected;
    /** The fields that say which row it is. */
    Map<String, Object> key;
    /** The key, and that the client may see the row. */
    Map<String, Object> filter;
  }

  private final AtTable table;
  private final Database database;
  private final WriteLayout layout;
  private final RowKeys keys;
  private final RowSql sql;
  private final WriteErrors errors;
  private final AtColumn version;
  private final boolean normalizes;
  private final Map<WriteMode, Rule> rules = new EnumMap<>(WriteMode.class);
  private final Clock clock;
  private final Supplier<String> uuids;

  /**
   * @throws IllegalArgumentException for a view, or a table with fields this version cannot write
   */
  public TableWriter(AtTable table, Database database) {
    this(table, database, Clock.systemUTC(), () -> UUID.randomUUID().toString());
  }

  TableWriter(AtTable table, Database database, Clock clock, Supplier<String> uuids) {
    if (table.view()) {
      throw new IllegalArgumentException(table.name() + " is a view: its rows cannot be written");
    }
    for (AtColumn column : table.columns().values()) {
      if (column.encrypted()) {
        throw new IllegalArgumentException(
            table.name() + "." + column.path() + ": @db.encrypted fields cannot be written yet");
      }
    }
    this.table = table;
    this.database = database;
    this.layout = table.writes();
    this.keys = new RowKeys(table);
    this.sql = new RowSql(table, database);
    this.errors = new WriteErrors(table);
    this.version =
        table.versionColumn() == null ? null : table.columns().get(table.versionColumn());
    this.normalizes = Normalizer.hasNormalizers(table.type());
    this.clock = clock;
    this.uuids = uuids;
    WriteChecks checks = new WriteChecks(table);
    for (WriteMode mode : WriteMode.values()) {
      var options = checks.options(mode);
      rules.put(
          mode, new Rule(table.type().validator(options), new PatchNormalizer(layout, options)));
    }
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /**
   * {@code POST /}: stores one row or a list of them, and answers with their ids. {@code
   * ?$onConflict=ignore} leaves out rows whose key is taken.
   */
  public Map<String, Object> insert(Object body, String query, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.INSERT);
    boolean ignore = ignoresConflicts(query);
    List<Map<String, Object>> rows = rows(body, WriteAction.INSERT, reads, writes);
    boolean many = body instanceof List;
    long now = clock.millis();
    for (Map<String, Object> row : rows) {
      row.keySet().removeAll(layout.updateOnly);
      fillIn(row, now);
    }
    normalize(rows, WriteMode.INSERT);
    validate(rows, WriteMode.INSERT);
    requireForeignKeys(rows, layout.requiredOnInsert);
    layout.ignored.forEach(path -> rows.forEach(row -> drop(row, path, false)));
    List<Object[]> cells = rows.stream().map(sql::cells).toList();
    boolean single = writes.check() == null && (!ignore || cells.size() < 2);
    Supplier<List<Object>> store =
        () -> {
          List<Object> ids =
              ignore ? new InsertIgnoring(table, database, sql).run(cells) : store(cells);
          check(writes, WriteAction.INSERT, filters(ids));
          return ids;
        };
    List<Object> ids = errors.writing(() -> single ? store.get() : database.transaction(store));
    if (ignore) {
      return many ? conflicts(ids) : conflict(ids.get(0));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    if (many) {
      out.put("insertedCount", ids.size());
      out.put("insertedIds", ids);
    } else if (ids.get(0) != null) {
      out.put("insertedId", ids.get(0));
    }
    return out;
  }

  /** {@code PUT /}: puts rows in place of those with the same keys. */
  public Map<String, Object> replace(Object body, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REPLACE);
    List<Item> items = items(body, rows(body, WriteAction.REPLACE, reads, writes));
    long now = clock.millis();
    for (Item item : items) {
      dropCreateOnly(item.row, reads);
      fillIn(item.row, now);
      stamp(item.row, now);
      layout.now.forEach(
          path -> {
            if (path.indexOf('.') < 0) {
              item.row.put(path, now);
            }
          });
    }
    prepare(items, WriteMode.REPLACE);
    requireForeignKeys(items.stream().map(item -> item.row).toList(), layout.requiredOnReplace);
    for (Item item : items) {
      layout.ignored.forEach(path -> drop(item.row, path, false));
      address(item, reads);
    }
    return change(
        body,
        items,
        WriteAction.REPLACE,
        writes,
        true,
        item -> sql.replace(sql.cells(item.row)));
  }

  /** {@code PATCH /}: changes the named fields of the rows with the same keys. */
  public Map<String, Object> update(Object body, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.UPDATE);
    List<Item> items = items(body, rows(body, WriteAction.UPDATE, reads, writes));
    long now = clock.millis();
    for (Item item : items) {
      dropCreateOnly(item.row, reads);
      stamp(item.row, now);
      item.row.keySet().removeIf(name -> layout.now.contains(name));
    }
    prepare(items, WriteMode.PATCH);
    for (Item item : items) {
      layout.ignored.forEach(path -> drop(item.row, path, false));
      layout.merge.stream()
          .filter(this::mergedThroughout)
          .sorted((a, b) -> b.length() - a.length())
          .forEach(path -> drop(item.row, path, true));
      address(item, reads);
    }
    return change(body, items, WriteAction.UPDATE, writes, false, item -> patch(item, now));
  }

  /** {@code DELETE /<id>}: removes the row a single value addresses. {@code id} is decoded. */
  public Map<String, Object> remove(String id, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REMOVE);
    return remove(keys.scalar(id, reads), reads);
  }

  /** {@code DELETE /?a=1&b=2}: removes the row the fields of a key address. */
  public Map<String, Object> removeByKey(String query, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REMOVE);
    return remove(
        keys.compound(RowKeys.formFields(query == null ? "" : query), reads), reads);
  }

  // ── Bodies ────────────────────────────────────────────────────────────────

  private static boolean ignoresConflicts(String query) {
    Map<String, Object> controls;
    try {
      controls =
          Values.object(
              QueryUrl.parseUrl(OneQuery.split(query == null ? "" : query).controls())
                  .get("controls"));
    } catch (QuerySyntaxException e) {
      throw RequestException.invalidQuery("", "Malformed query string: " + e.getMessage());
    }
    for (String control : controls.keySet()) {
      if (!control.equals("$onConflict")) {
        throw RequestException.invalidQuery(
            control, "Unsupported control \"" + control + "\" on insert");
      }
    }
    Object mode = controls.get("$onConflict");
    if (mode != null && !mode.equals("error") && !mode.equals("ignore")) {
      throw RequestException.invalidQuery(
          "$onConflict",
          "$onConflict must be \"error\" or \"ignore\", got " + AtJson.write(mode));
    }
    return "ignore".equals(mode);
  }

  /** The rows of a body, as objects of their own. */
  private List<Map<String, Object>> rows(
      Object body, WriteAction action, ReadRules reads, WriteRules writes) {
    boolean many = body instanceof List;
    List<?> given = many ? (List<?>) body : Collections.singletonList(body);
    for (int i = 0; i < given.size(); i++) {
      if (!(given.get(i) instanceof Map)) {
        throw RequestException.badRequest(
            many ? "[" + i + "]" : "", "Expected an object", "EXPECTED_OBJECT", null);
      }
    }
    List<Map<String, Object>> out = new ArrayList<>(given.size());
    given.forEach(row -> out.add(Values.object(Values.copy(row))));
    if (reads != ReadRules.ALL) {
      out.forEach(row -> refuseHidden(row, "", reads));
    }
    if (writes != WriteRules.ALL) {
      WriteMode mode =
          switch (action) {
            case INSERT -> WriteMode.INSERT;
            case REPLACE -> WriteMode.REPLACE;
            default -> WriteMode.PATCH;
          };
      normalize(out, mode);
      out.replaceAll(row -> Values.object(Values.copy(writes.incoming(action, row))));
    }
    return out;
  }

  /** A field hidden from the client is no field to write either. */
  private void refuseHidden(Object value, String path, ReadRules reads) {
    if (value instanceof List<?> items) {
      items.forEach(item -> refuseHidden(item, path, reads));
    } else if (value instanceof Map<?, ?> object) {
      object.forEach(
          (name, item) -> {
            // (an operator, or the version)
            boolean field = !((String) name).startsWith("$");
            String at = !field ? path : path.isEmpty() ? (String) name : path + "." + name;
            if (field && !reads.visible(at)) {
              throw RequestException.unknownField(at);
            }
            if (!name.equals("$cas")) {
              refuseHidden(item, at, reads);
            }
          });
    }
  }

  private List<Item> items(Object body, List<Map<String, Object>> rows) {
    List<Item> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      Item item = new Item();
      item.row = rows.get(i);
      item.expected = expectedVersion(item.row, body instanceof List ? "[" + i + "]." : "");
      item.at = rows.size() > 1 ? "[" + i + "]." : "";
      out.add(item);
    }
    return out;
  }

  /** Takes the version a client read out of its row: {@code version}, or {@code $cas}. */
  private Object expectedVersion(Map<String, Object> row, String at) {
    if (version == null) {
      if (row.containsKey("$cas")) {
        throw RequestException.invalidQuery(
            "$cas", "$cas operator: table has no @db.column.version; cannot use $cas");
      }
      return null;
    }
    String field = version.path();
    Object read = row.get(field) instanceof Number n && Double.isFinite(n.doubleValue()) ? n : null;
    if (!row.containsKey("$cas")) {
      if (read == null) {
        return null;
      }
      row.remove(field);
      return integer(read, field, "");
    }
    if (!(row.remove("$cas") instanceof Map<?, ?> given)) {
      throw RequestException.invalidQuery(at + "$cas", "$cas operator: must be a plain object");
    }
    if (given.size() != 1) {
      throw RequestException.invalidQuery(
          at + "$cas",
          given.isEmpty()
              ? "$cas operator: must contain a single version entry"
              : "$cas operator: expected exactly one entry (v1 single-column CAS)");
    }
    String name = (String) given.keySet().iterator().next();
    if (!name.equals(field)) {
      throw RequestException.invalidQuery(
          at + "$cas." + name,
          "$cas operator: key \"" + name + "\" does not match version column \"" + field + "\"");
    }
    Object expected = integer(given.get(name), field, at);
    if (read != null && !Values.same(read, expected)) {
      throw RequestException.invalidQuery(
          at + "$cas", "Ambiguous version: \"" + field + "\" and \"$cas." + field + "\" differ");
    }
    row.remove(field);
    return expected;
  }

  private static Object integer(Object value, String field, String at) {
    if (value instanceof Number n && Numbers.isIntegral(n)) {
      return n;
    }
    throw RequestException.invalidQuery(
        at + "$cas." + field, "$cas operator: value for \"" + field + "\" must be an integer");
  }

  // ── Values the server sets ────────────────────────────────────────────────

  private void fillIn(Map<String, Object> row, long now) {
    for (WriteLayout.Default filled : layout.defaults) {
      put(
          row,
          filled.path(),
          false,
          () ->
              filled.function() == null
                  ? Values.copy(filled.value())
                  : filled.function().equals("now") ? (Object) now : uuid(filled.path()));
    }
  }

  private Object uuid(String path) {
    AtColumn column = table.columns().get(path);
    return column == null ? uuids.get() : Normalizer.normalize(column.type(), uuids.get());
  }

  /** Drops what an update may not write, and sets the time of objects it does write. */
  private void stamp(Map<String, Object> row, long now) {
    row.keySet().removeAll(layout.count);
    row.keySet()
        .removeIf(name -> layout.insertOnly.contains(name) && !layout.createOnly.contains(name));
    for (String path : layout.now) {
      if (path.indexOf('.') > 0) {
        put(row, path, true, () -> now);
      }
    }
  }

  /** Sets a value in every object at the path before its last name: also in lists and operators. */
  private static void put(Object at, String path, boolean always, Supplier<Object> value) {
    if (at instanceof List<?> items) {
      items.forEach(item -> put(item, path, always, value));
      return;
    }
    if (!(at instanceof Map)) {
      return;
    }
    Map<String, Object> object = Values.object(at);
    int dot = path.indexOf('.');
    if (dot < 0) {
      if (always || !object.containsKey(path)) {
        object.put(path, value.get());
      }
      return;
    }
    Object next = object.get(path.substring(0, dot));
    String rest = path.substring(dot + 1);
    if (always
        && next instanceof Map<?, ?> ops
        && ops.keySet().stream().anyMatch(op -> ((String) op).startsWith("$"))) {
      ops.forEach(
          (op, items) -> {
            if (!op.equals("$remove")) {
              put(items, rest, true, value);
            }
          });
    } else {
      put(next, rest, always, value);
    }
  }

  /** {@code @db.writable.create} fields stay as inserted; one that finds the row may be there. */
  private void dropCreateOnly(Map<String, Object> row, ReadRules reads) {
    if (layout.createOnly.isEmpty()) {
      return;
    }
    Set<String> key;
    try {
      key = keyOf(row, reads).keySet();
    } catch (RequestException e) {
      key = Set.of();
    }
    Set<String> dropped = new HashSet<>(layout.createOnly);
    dropped.removeAll(key);
    row.keySet().removeAll(dropped);
  }

  /** Removes the value at a path, in lists and operators too; {@code emptyOnly}: only {@code {}}. */
  private static void drop(Object at, String path, boolean emptyOnly) {
    if (at instanceof List<?> items) {
      items.forEach(item -> drop(item, path, emptyOnly));
      return;
    }
    if (!(at instanceof Map)) {
      return;
    }
    Map<String, Object> object = Values.object(at);
    int dot = path.indexOf('.');
    String name = dot < 0 ? path : path.substring(0, dot);
    if (!object.containsKey(name)) {
      object.forEach(
          (op, items) -> {
            if (op.startsWith("$") && items instanceof List) {
              drop(items, path, emptyOnly);
            }
          });
    } else if (dot > 0) {
      drop(object.get(name), path.substring(dot + 1), emptyOnly);
    } else if (!emptyOnly || object.get(name) instanceof Map<?, ?> map && map.isEmpty()) {
      object.remove(name);
    }
  }

  private boolean mergedThroughout(String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!layout.merge.contains(path.substring(0, dot))) {
        return false;
      }
    }
    return true;
  }

  // ── Validation ────────────────────────────────────────────────────────────

  private void normalize(List<Map<String, Object>> rows, WriteMode mode) {
    if (!normalizes) {
      return;
    }
    Rule rule = rules.get(mode);
    if (mode == WriteMode.PATCH) {
      rows.forEach(row -> rule.patches.row(table.type(), row, ""));
    } else {
      rows.replaceAll(row -> Values.object(rule.patches.whole(table.type(), row)));
    }
  }

  private void validate(List<Map<String, Object>> rows, WriteMode mode) {
    Validator validator = rules.get(mode).validator;
    for (int i = 0; i < rows.size(); i++) {
      String at = rows.size() > 1 ? "[" + i + "]." : "";
      List<ValidationError> found =
          validator.validate(rows.get(i), new WriteChecks.Pass(mode, at));
      if (!found.isEmpty()) {
        throw invalid(found, at);
      }
    }
  }

  private static ValidationException invalid(List<ValidationError> errors, String at) {
    return new ValidationException(
        at.isEmpty() ? errors : errors.stream().map(error -> error.at(at + error.path())).toList());
  }

  private void prepare(List<Item> items, WriteMode mode) {
    List<Map<String, Object>> rows = new ArrayList<>();
    items.forEach(item -> rows.add(item.row));
    normalize(rows, mode);
    validate(rows, mode);
    for (int i = 0; i < rows.size(); i++) {
      items.get(i).row = rows.get(i);
    }
  }

  /** The validator lets foreign keys be missing: a related row may be given instead. */
  private void requireForeignKeys(List<Map<String, Object>> rows, List<String> required) {
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> row = rows.get(i);
      List<ValidationError> missing = new ArrayList<>();
      for (String path : required) {
        int dot = path.lastIndexOf('.');
        boolean asked = dot < 0 || Values.at(row, path.substring(0, dot)) instanceof Map;
        if (asked && !Values.has(row, path)) {
          missing.add(required(path));
        }
      }
      if (!missing.isEmpty()) {
        throw invalid(missing, rows.size() > 1 ? "[" + i + "]." : "");
      }
    }
  }

  private ValidationError required(String path) {
    AtNode type = table.columns().get(path).type();
    return type.validator().validate(Undefined.INSTANCE).get(0).at(path);
  }

  /** A patch may leave a write-only field out of an object it sends whole, if there is one. */
  private void requireSecrets(Item item) {
    for (String path : layout.secrets) {
      int dot = path.lastIndexOf('.');
      if (!(Values.at(item.row, path.substring(0, dot)) instanceof Map)
          || Values.has(item.row, path)) {
        continue;
      }
      Map<String, Object> none = new LinkedHashMap<>();
      none.put(path, null);
      if (database.count(sql.count(Map.of("$and", List.of(item.filter, none)))) > 0) {
        throw invalid(List.of(required(path)), item.at);
      }
    }
  }

  // ── Keys ──────────────────────────────────────────────────────────────────

  /** The filter for the one row a body is about: by primary key, else by a unique index. */
  private Map<String, Object> keyOf(Map<String, Object> row, ReadRules reads) {
    // (a primary key to be counted up is no key, and no other key is asked then)
    if (table.primaryKey().stream().anyMatch(field -> Values.fieldOp(row.get(field)) != null)) {
      throw missingKey();
    }
    List<AtTable.RowId> ids = new ArrayList<>(keys.visible(reads));
    // (a key of one field goes before one of several)
    ids.sort(
        Comparator.comparingInt(
            id -> id.primary() ? 0 : id.fields().size() == 1 ? 1 : 2));
    for (AtTable.RowId id : ids) {
      Map<String, Object> out = new LinkedHashMap<>();
      for (String field : id.fields()) {
        Object value = row.get(field);
        // (null is the key of any number of rows; one to be counted up does not say which row)
        if (value == null || Values.fieldOp(value) != null) {
          out = null;
          break;
        }
        AtColumn column = table.columns().get(field);
        if (column != null) {
          RowSql.checkKey(column, value);
        }
        out.put(field, value);
      }
      if (out != null) {
        return out;
      }
    }
    throw missingKey();
  }

  private RequestException missingKey() {
    boolean keyed = !table.primaryKey().isEmpty();
    String first = keyed ? table.primaryKey().get(0) : "";
    String message =
        keyed
            ? "Missing primary key field \"" + first + "\" in payload"
            : "No primary key defined — cannot extract filter";
    return RequestException.of(
        400,
        "Bad Request",
        message,
        "NOT_FOUND",
        List.of(RequestException.entry(first, message, null, null)));
  }

  /** The filters of rows by the ids an insert gave. */
  private List<Map<String, Object>> filters(List<Object> ids) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object id : ids) {
      if (id instanceof Map) {
        out.add(Values.object(id));
      } else if (id != null && id != InsertIgnoring.CONFLICT) {
        out.add(Map.of(table.primaryKey().get(0), id));
      }
    }
    return out;
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** Inserts the rows and gives their ids. */
  private List<Object> store(List<Object[]> cells) {
    List<RowSql.Insert> inserts = sql.inserts(cells);
    return inserts.size() < 2
        ? store(cells, inserts)
        : database.transaction(() -> store(cells, inserts));
  }

  private List<Object> store(List<Object[]> cells, List<RowSql.Insert> inserts) {
    List<Object> out = new ArrayList<>(cells.size());
    for (RowSql.Insert insert : inserts) {
      if (sql.keys().isEmpty()) {
        database.update(insert.sql());
        out.addAll(Collections.nCopies(insert.rows(), null));
        continue;
      }
      for (Object[] made : database.select(insert.sql().then(sql.returningKeys()), sql.keys())) {
        out.add(sql.id(cells.get(out.size()), made));
      }
    }
    return out;
  }

  private interface Statement {
    /** The changes of a row, or null for none. */
    RowSql.Update of(Item item);
  }

  private Map<String, Object> change(
      Object body,
      List<Item> items,
      WriteAction action,
      WriteRules writes,
      boolean whole,
      Statement statement) {
    boolean check = writes.check() != null;
    Supplier<long[]> run =
        () -> {
          long matched = 0;
          long modified = 0;
          List<Map<String, Object>> stored = new ArrayList<>();
          for (Item item : items) {
            if (version != null && item.row.containsKey(version.path())) {
              throw RequestException.versionWrite(version.path());
            }
            RowSql.Update update = statement.of(item);
            if (update == null) {
              // (nothing to write, but the client learns whether there is such a row)
              matched += database.count(sql.count(item.filter)) > 0 ? 1 : 0;
              if (check) {
                stored.addAll(find(item.filter));
              }
              continue;
            }
            boolean bumps =
                version != null
                    && (whole || item.expected != null || !RowPatch.exempt(table, item.row));
            if (bumps) {
              update.bump(version);
            }
            Sql text = update.where(item.filter, version, item.expected, check);
            long changed;
            if (check) {
              List<Object[]> keys = database.select(text, sql.keys());
              keys.forEach(cells -> stored.add(filter(cells)));
              changed = keys.size();
            } else {
              changed = database.update(text);
            }
            matched += Math.min(changed, 1);
            modified += changed;
          }
          check(writes, action, stored);
          return new long[] {matched, modified};
        };
    boolean single = items.size() == 1 && !check && !readsFirst(items.get(0));
    long[] counts = errors.writing(() -> single ? run.get() : database.transaction(run));
    if (counts[0] == 0 && !(body instanceof List) && items.get(0).expected != null) {
      throw mismatch(items.get(0));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("matchedCount", counts[0]);
    out.put("modifiedCount", counts[1]);
    return out;
  }

  /** Whether a patch builds on stored values, which must not change in between. */
  private boolean readsFirst(Item item) {
    return !layout.secrets.isEmpty()
        || layout.arrays.stream().anyMatch(path -> Values.at(item.row, path) instanceof Map);
  }

  private RowSql.Update patch(Item item, long now) {
    requireSecrets(item);
    Map<String, Object> row = item.row;
    row.keySet().removeAll(item.key.keySet());
    row.keySet().removeIf(this::derived);
    row.keySet().removeAll(layout.insertOnly);
    RowPatch patch = new RowPatch(table, row);
    if (patch.isEmpty() && item.expected == null) {
      return null;
    }
    for (String path : layout.now) {
      if (path.indexOf('.') < 0) {
        patch.values.put(path, now);
      }
    }
    layout.count.forEach(path -> patch.ops.put(path, new Values.FieldOp(false, 1)));
    return sql.patch(patch, lists(item, patch));
  }

  private boolean derived(String name) {
    AtColumn column = table.columns().get(name);
    return column != null && column.derived();
  }

  /** The lists array operators come to, of the row as it is and stays until the write. */
  private Map<String, List<Object>> lists(Item item, RowPatch patch) {
    if (patch.arrays.isEmpty()) {
      return Map.of();
    }
    List<AtColumn> columns = new ArrayList<>(patch.read());
    List<Object[]> found =
        database.select(sql.select(columns, item.filter, " LIMIT 1 FOR UPDATE"), columns);
    Map<String, List<Object>> out = new LinkedHashMap<>();
    for (int i = 0; i < columns.size(); i++) {
      AtColumn column = columns.get(i);
      Object cell = found.isEmpty() ? null : found.get(0)[i];
      Object stored =
          cell instanceof String text ? AtJson.parse(text) : cell;
      out.put(
          column.path(),
          new ArrayPatch(column, layout.merge.contains(column.path()))
              .apply(stored, patch.arrays.get(column.path())));
    }
    return out;
  }

  private void address(Item item, ReadRules reads) {
    item.key = keyOf(item.row, reads);
    item.filter = within(item.key, reads);
  }

  /** The filter for rows the client may see. */
  private static Map<String, Object> within(Map<String, Object> filter, ReadRules reads) {
    Map<String, Object> scope = reads.scope();
    return scope == null || scope.isEmpty() ? filter : Map.of("$and", List.of(filter, scope));
  }

  private Map<String, Object> remove(List<Map<String, Object>> candidates, ReadRules reads) {
    // (the first key that addresses a row wins, as when reading one)
    for (Map<String, Object> key : candidates) {
      Map<String, Object> filter = within(key, reads);
      long removed = errors.removing(() -> database.update(sql.delete(filter)));
      if (removed > 0) {
        return Map.of("deletedCount", removed);
      }
    }
    throw RequestException.notFound();
  }

  // ── After the write ───────────────────────────────────────────────────────

  private List<Map<String, Object>> find(Map<String, Object> filter) {
    return database.select(sql.select(sql.keys(), filter, " LIMIT 1"), sql.keys()).stream()
        .map(this::filter)
        .toList();
  }

  private Map<String, Object> filter(Object[] cells) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < cells.length; i++) {
      out.put(sql.keys().get(i).path(), cells[i]);
    }
    return out;
  }

  private void check(WriteRules writes, WriteAction action, List<Map<String, Object>> stored) {
    WriteRules.Check check = writes.check();
    if (check == null) {
      return;
    }
    if (sql.keys().isEmpty()) {
      throw new IllegalStateException(
          table.name() + " has no primary key: writes cannot be checked");
    }
    List<Map<String, Object>> rows = stored.stream().distinct().toList();
    check.check(
        new WriteRules.Written() {
          @Override
          public WriteAction action() {
            return action;
          }

          @Override
          public List<Map<String, Object>> rows() {
            return rows;
          }

          @Override
          public long matching(Map<String, Object> condition) {
            return rows.isEmpty()
                ? 0
                : database.count(
                    sql.count(Map.of("$and", List.of(Map.of("$or", rows), condition))));
          }
        });
  }

  /** Why a write with a version changed nothing: there is no such row, or it has another one. */
  private RequestException mismatch(Item item) {
    item.key.forEach((path, value) -> table.columns().get(path).kinds().check(path, value));
    List<Object[]> found =
        database.select(
            sql.select(List.of(version), item.filter, " LIMIT 1"), List.of(version));
    return found.isEmpty()
        ? RequestException.notFound()
        : RequestException.versionMismatch(found.get(0)[0]);
  }

  private static Map<String, Object> conflict(Object id) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (id != InsertIgnoring.CONFLICT && id != null) {
      out.put("insertedId", id);
    }
    out.put("conflict", id == InsertIgnoring.CONFLICT);
    return out;
  }

  private static Map<String, Object> conflicts(List<Object> ids) {
    List<Object> stored = new ArrayList<>();
    List<Integer> inserted = new ArrayList<>();
    List<Integer> conflicts = new ArrayList<>();
    for (int i = 0; i < ids.size(); i++) {
      if (ids.get(i) == InsertIgnoring.CONFLICT) {
        conflicts.add(i);
      } else {
        inserted.add(i);
        stored.add(ids.get(i));
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("insertedCount", stored.size());
    out.put("insertedIds", stored);
    out.put("inserted", inserted);
    out.put("conflicts", conflicts);
    return out;
  }
}
