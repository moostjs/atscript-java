package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.Normalizer;
import dev.atscript.Undefined;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.Validator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Writes rows of one table, with the related rows given inside them. A write has two steps: rows are
 * prepared, which needs no database; then they are stored, in the transaction of the caller.
 */
final class RowWriter {
  private record Rule(Validator validator, PatchNormalizer patches) {}

  /** One row on its way to the database. */
  static final class Item {
    /** Where errors find it: {@code [2].} in a list. */
    String at = "";
    Map<String, Object> row;
    /** The version the client read, or null. */
    Object expected;
    /** The fields that say which row it is. */
    Map<String, Object> key;
    /** The key, and that the client may see the row. */
    Map<String, Object> filter;
    /** The field that refers to the row it is changed through, or null. */
    String owner;
    /** It was there when the request was checked: it is a conflict when it is gone. */
    boolean strict;
  }

  /** Stored rows with their ids, {@link InsertIgnoring#CONFLICT} for one that was left out. */
  record Stored(List<Object> ids, List<Map<String, Object>> rows) {
    private Stored without(Object id) {
      if (!ids.contains(id)) {
        return this;
      }
      Stored out = new Stored(new ArrayList<>(), new ArrayList<>());
      for (int i = 0; i < ids.size(); i++) {
        if (ids.get(i) != id) {
          out.ids.add(ids.get(i));
          out.rows.add(rows.get(i));
        }
      }
      return out;
    }
  }

  /** What became of changed rows; {@code keys} finds them, when it was asked for. */
  record Changed(boolean[] matched, long modified, List<Map<String, Object>> keys) {
    long count() {
      long out = 0;
      for (boolean one : matched) {
        out += one ? 1 : 0;
      }
      return out;
    }
  }

  private final AtTable table;
  private final Database database;
  private final ServerValues values;
  private final WriteLayout layout;
  private final RowKeys keys;
  private final RowSql sql;
  private final WriteErrors errors;
  private final AtColumn version;
  private final boolean normalizes;
  private final Map<WriteMode, Rule> rules = new EnumMap<>(WriteMode.class);
  private final RelatedChecks checks;
  private final RelatedRows related;

  RowWriter(AtTable table, RowWriters writers) {
    this.table = table;
    this.database = writers.database;
    this.values = new ServerValues(table, writers.uuids);
    this.layout = table.writes();
    this.keys = new RowKeys(table);
    this.sql = new RowSql(table, database);
    this.errors = new WriteErrors(table);
    this.version =
        table.versionColumn() == null ? null : table.columns().get(table.versionColumn());
    this.normalizes = Normalizer.hasNormalizers(table.type());
    this.checks = new RelatedChecks(table, writers);
    this.related = new RelatedRows(table, writers, checks);
    WriteChecks valid = new WriteChecks(table);
    for (WriteMode mode : WriteMode.values()) {
      var options = valid.options(mode);
      rules.put(
          mode, new Rule(table.type().validator(options), new PatchNormalizer(valid, options)));
    }
  }

  /** Why rows of a table cannot be written, or null. */
  static String problem(AtTable table, Database database) {
    return table.view()
        ? table.name() + " is a view: its rows cannot be written"
        : FieldCipher.problem(table, database);
  }

  AtTable table() {
    return table;
  }

  RelatedChecks checks() {
    return checks;
  }

  RowSql sql() {
    return sql;
  }

  AtColumn version() {
    return version;
  }

  /** Whether an insert fills the field in, before the database sees the row. */
  boolean fills(String field) {
    return layout.defaults.stream().anyMatch(filled -> filled.path().equals(field));
  }

  // ── Inserts ───────────────────────────────────────────────────────────────

  /** Makes rows ready to be stored. */
  void prepareInsert(List<Map<String, Object>> rows, Level level, boolean ignore) {
    requireDepth(rows, level);
    fresh(rows, level.now());
    if (level.depth() == 0) {
      normalize(rows, WriteMode.INSERT);
    }
    if (ignore) {
      checks.linkByKey(rows);
    }
    validate(rows, WriteMode.INSERT, level.depth() == 0);
    requireForeignKeys(rows, layout.requiredOnInsert, List.of());
    rows.forEach(values::dropIgnored);
    if (ignore) {
      checks.refuseTo(rows);
    }
  }

  /** Stores prepared rows. Needs a transaction for several, and for rows with others inside. */
  Stored insert(List<Map<String, Object>> rows, Level level, boolean ignore) {
    return errors.writing(
        () -> {
          if (!checks.in(rows)) {
            return new Stored(store(rows, ignore), rows);
          }
          RelatedChecks.Plan plan = checks.planInsert(rows, level, null);
          checks.check(rows, WriteMode.INSERT, level, null, true);
          related.insertTo(rows, level);
          Stored stored = new Stored(store(rows, ignore), rows);
          related.insertRest(stored.without(InsertIgnoring.CONFLICT), level, plan);
          return stored;
        });
  }

  Stored insertAll(List<Map<String, Object>> rows, Level level) {
    prepareInsert(rows, level, false);
    return insert(rows, level, false);
  }

  /** Takes out what an insert may not set, and fills in what the server sets. */
  private void fresh(List<Map<String, Object>> rows, long now) {
    for (Map<String, Object> row : rows) {
      if (!layout.updateOnly.isEmpty()) {
        row.keySet().removeAll(layout.updateOnly);
        for (AtTable.Relation relation : table.relations()) {
          // (a row referred to would set such a field)
          if (RelatedEntries.target(row, relation) != null
              && RelatedEntries.to(relation)
              && relation.local().stream().anyMatch(layout.updateOnly::contains)) {
            row.remove(relation.name());
          }
        }
      }
      values.fillIn(row, now, false);
    }
  }

  private List<Object> store(List<Map<String, Object>> rows, boolean ignore) {
    List<Object[]> cells = rows.stream().map(sql::cells).toList();
    return ignore ? new InsertIgnoring(table, database, sql).run(cells) : store(cells);
  }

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
      Function<String, Object> written = sql.written(cells.get(insert.first()));
      if (sql.keys().isEmpty()) {
        sql.writing(written, () -> database.update(insert.sql()));
        out.addAll(Collections.nCopies(insert.rows(), null));
        continue;
      }
      List<Object[]> rows = cells.subList(insert.first(), insert.first() + insert.rows());
      for (Object[] made : sql.writing(written, () -> sql.insert(insert, rows))) {
        out.add(sql.id(cells.get(out.size()), made));
      }
    }
    return out;
  }

  // ── Changes ───────────────────────────────────────────────────────────────

  /** {@code owner}: the field the rows are changed through; {@code strict}: which must be there. */
  private List<Item> items(List<Map<String, Object>> rows, String owner, boolean[] strict) {
    List<Item> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      Item item = new Item();
      item.row = rows.get(i);
      item.expected = takeCas(item.row, version, "");
      item.at = rows.size() > 1 ? "[" + i + "]." : "";
      item.owner = owner;
      item.strict = strict != null && strict[i];
      out.add(item);
    }
    return out;
  }

  /** Makes rows ready to take the place of those with their keys. */
  void prepareReplace(List<Item> items, Level level) {
    requireDepth(rowsOf(items), level);
    for (Item item : items) {
      dropCreateOnly(item, level.reads());
      values.fillIn(item.row, level.now(), true);
      values.stamp(item.row, level.now());
      layout.now.forEach(
          path -> {
            if (path.indexOf('.') < 0) {
              item.row.put(path, level.now());
            }
          });
    }
    prepare(items, WriteMode.REPLACE, level);
    requireForeignKeys(rowsOf(items), layout.requiredOnReplace, List.of());
    for (Item item : items) {
      values.dropIgnored(item.row);
      address(item, level.reads());
    }
  }

  Changed replace(List<Item> items, Level level, boolean returnKeys) {
    return errors.writing(
        () -> {
          Statement statement = item -> sql.replace(sql.cells(item.row));
          List<Map<String, Object>> rows = rowsOf(items);
          if (!checks.in(rows)) {
            return change(items, true, returnKeys, null, statement);
          }
          List<Map<String, Object>> given = copies(rows);
          RelatedChecks.Plan plan = checks.plan(given, WriteMode.REPLACE, level);
          checks.check(given, WriteMode.REPLACE, level, plan, true);
          boolean[] refers =
              checks.keepTo(items, pinned(items, item -> checks.refers(item.row)), version);
          related.replaceTo(rows, level);
          Changed changed = change(items, true, returnKeys, refers, statement);
          related.change(matched(given, changed), WriteMode.REPLACE, level, plan);
          return changed;
        });
  }

  void replaceAll(List<Map<String, Object>> rows, String owner, boolean[] strict, Level level) {
    List<Item> items = items(rows, owner, strict);
    prepareReplace(items, level);
    replace(items, level, false);
  }

  /** Makes patches ready to be applied to the rows with their keys. */
  void prepareUpdate(List<Item> items, Level level) {
    requireDepth(rowsOf(items), level);
    for (Item item : items) {
      dropCreateOnly(item, level.reads());
      values.stamp(item.row, level.now());
      item.row.keySet().removeIf(name -> layout.now.contains(name));
    }
    prepare(items, WriteMode.PATCH, level);
    for (Item item : items) {
      values.dropIgnored(item.row);
      values.dropEmpty(item.row);
      refuseSealedChanges(item.row);
      address(item, level.reads());
    }
  }

  /** A sealed value can only be given anew: the database cannot add to it. */
  private void refuseSealedChanges(Map<String, Object> patch) {
    if (!table.sealed()) {
      return;
    }
    for (AtColumn column : table.columns().values()) {
      if (column.encrypted()
          && Values.at(patch, column.path()) instanceof Map<?, ?> value
          && value.keySet().stream().anyMatch(key -> ((String) key).startsWith("$"))) {
        throw RequestException.sealing(
            column.path(),
            "Operator patch ops are not allowed on encrypted field \"" + column.path()
                + "\" — assign a plain value instead (it re-encrypts)",
            "ENC_FIELD_PATCH_OP");
      }
    }
  }

  Changed update(List<Item> items, Level level, boolean returnKeys) {
    return errors.writing(
        () -> {
          items.forEach(this::requireSecrets);
          Statement statement = item -> patch(item, level.now());
          List<Map<String, Object>> rows = rowsOf(items);
          if (!checks.in(rows)) {
            return change(items, false, returnKeys, null, statement);
          }
          List<Map<String, Object>> given = copies(rows);
          String key = table.primaryKey().size() == 1 ? table.primaryKey().get(0) : null;
          List<Map<String, Object>> pinned =
              pinned(
                  items,
                  item ->
                      checks.refers(item.row)
                          || key != null
                              && !item.row.containsKey(key)
                              && checks.referred(item.row));
          for (int i = 0; i < given.size(); i++) {
            // (related rows are changed by the primary key)
            if (key != null && pinned.get(i) != null) {
              given.get(i).putIfAbsent(key, pinned.get(i).get(key));
            }
          }
          RelatedChecks.Plan plan = checks.plan(given, WriteMode.PATCH, level);
          checks.check(given, WriteMode.PATCH, level, plan, false);
          List<RelatedChecks.Patches> patches = checks.planTo(rows, pinned);
          Changed changed = change(items, false, returnKeys, null, statement);
          related.patchTo(patches, changed.matched, level);
          related.change(matched(given, changed), WriteMode.PATCH, level, plan);
          return changed;
        });
  }

  void updateAll(List<Map<String, Object>> rows, String owner, boolean[] strict, Level level) {
    List<Item> items = items(rows, owner, strict);
    prepareUpdate(items, level);
    update(items, level, false);
  }

  void removeAll(Map<String, Object> filter, ReadRules reads) {
    errors.removing(() -> database.update(sql.deleteAll(within(filter, reads))));
  }

  long remove(Map<String, Object> key, ReadRules reads) {
    return errors.removing(() -> database.update(sql.delete(within(key, reads))));
  }

  private static List<Map<String, Object>> rowsOf(List<Item> items) {
    return items.stream().map(item -> item.row).toList();
  }

  private static List<Map<String, Object>> copies(List<Map<String, Object>> rows) {
    List<Map<String, Object>> out = new ArrayList<>(rows.size());
    rows.forEach(row -> out.add(new LinkedHashMap<>(row)));
    return out;
  }

  private static List<Map<String, Object>> matched(
      List<Map<String, Object>> rows, Changed changed) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      if (changed.matched[i]) {
        out.add(rows.get(i));
      }
    }
    return out;
  }

  /** The stored key, version and references of the rows that need them; null for the others. */
  private List<Map<String, Object>> pinned(List<Item> items, Predicate<Item> needed) {
    List<Map<String, Object>> out = new ArrayList<>(Collections.nCopies(items.size(), null));
    List<Item> asked = items.stream().filter(needed).toList();
    if (asked.isEmpty()) {
      return out;
    }
    Set<String> fields = new LinkedHashSet<>(table.primaryKey());
    if (version != null) {
      fields.add(version.path());
    }
    for (AtTable.Relation relation : table.relations()) {
      if (relation.direction().equals("to")) {
        fields.addAll(relation.local());
      }
    }
    asked.forEach(item -> fields.addAll(item.key.keySet()));
    List<String> read = List.copyOf(fields);
    List<Map<String, Object>> filters = asked.stream().map(item -> item.filter).toList();
    List<Map<String, Object>> found =
        find(
            read,
            filters.size() == 1 ? filters.get(0) : Map.of("$or", filters),
            ReadRules.ALL,
            "");
    // (rows may be found by different keys: one index for each)
    Map<Set<String>, Map<String, Map<String, Object>>> byKey = new HashMap<>();
    Set<Map<String, Object>> known = Collections.newSetFromMap(new IdentityHashMap<>());
    for (int i = 0; i < out.size(); i++) {
      if (needed.test(items.get(i))) {
        Map<String, Object> key = items.get(i).key;
        Map<String, Object> row =
            byKey
                .computeIfAbsent(key.keySet(), names -> index(found, List.copyOf(names)))
                .get(RelatedEntries.text(key, List.copyOf(key.keySet())));
        if (row != null) {
          out.set(i, row);
          known.add(row);
        }
      }
    }
    // (the database may compare keys in a way of its own: these are asked for one by one)
    for (int i = 0; known.size() < found.size() && i < out.size(); i++) {
      if (out.get(i) == null && needed.test(items.get(i))) {
        List<Map<String, Object>> own = find(read, items.get(i).filter, ReadRules.ALL, " LIMIT 1");
        out.set(i, own.isEmpty() ? null : own.get(0));
      }
    }
    return out;
  }

  private static Map<String, Map<String, Object>> index(
      List<Map<String, Object>> rows, List<String> key) {
    Map<String, Map<String, Object>> out = new HashMap<>();
    rows.forEach(row -> out.putIfAbsent(RelatedEntries.text(row, key), row));
    return out;
  }

  private interface Statement {
    /** The changes of a row, or null for none. */
    RowSql.Update of(Item item);
  }

  /** {@code needed}: rows whose related rows are written already. */
  private Changed change(
      List<Item> items, boolean whole, boolean returnKeys, boolean[] needed, Statement statement) {
    boolean[] matched = new boolean[items.size()];
    long modified = 0;
    List<Map<String, Object>> stored = new ArrayList<>();
    for (int i = 0; i < matched.length; i++) {
      Item item = items.get(i);
      if (version != null && item.row.containsKey(version.path())) {
        throw RequestException.versionWrite(version.path());
      }
      RowSql.Update update = statement.of(item);
      if (update == null) {
        // (nothing to write, but the client learns whether there is such a row)
        matched[i] = database.count(sql.count(item.filter)) > 0;
        if (returnKeys) {
          stored.addAll(keysOf(item.filter, ""));
        }
      } else {
        boolean bumps =
            version != null
                && (whole || item.expected != null || !RowPatch.exempt(table, item.row));
        if (bumps) {
          update.bump(version);
        }
        boolean returned = returnKeys && table.dialect().returnsRows();
        List<Map<String, Object>> found =
            returnKeys && !returned ? keysOf(item.filter, table.dialect().locked()) : List.of();
        Sql text =
            update.where(
                found.isEmpty() ? item.filter : found.get(0), version, item.expected, returned);
        long changed;
        if (returned) {
          List<Object[]> keys =
              sql.writing(update.written(), () -> database.select(text, sql.keys()));
          keys.forEach(cells -> stored.add(filter(cells)));
          changed = keys.size();
        } else {
          changed = sql.writing(update.written(), () -> database.update(text));
          stored.addAll(changed > 0 ? found : List.of());
        }
        matched[i] = changed > 0;
        modified += changed;
      }
      if (!matched[i] && (item.strict || needed != null && needed[i])) {
        String message = "The record changed during the write — nothing was written, retry";
        throw RequestException.conflict(
            "CONFLICT", List.of(RequestException.entry("", message, null, null)));
      }
    }
    return new Changed(matched, modified, stored);
  }

  /** Whether a patch builds on stored values, which must not change in between. */
  boolean readsFirst(Item item) {
    return !layout.secrets.isEmpty()
        || layout.arrays.stream().anyMatch(path -> Values.at(item.row, path) instanceof Map);
  }

  private RowSql.Update patch(Item item, long now) {
    Map<String, Object> row = item.row;
    table.relations().forEach(relation -> row.remove(relation.name()));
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
        database.select(sql.select(columns, item.filter, " LIMIT 1" + table.dialect().locked()), columns);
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

  // ── Checks of rows inside others, before anything is written ──────────────

  /**
   * What a write of the rows would refuse. In two passes: first the links between rows, then the rows
   * that refer to new ones.
   */
  void checkGiven(
      List<Map<String, Object>> given,
      WriteMode mode,
      Level level,
      List<String> filled,
      Set<AtTable> written,
      boolean links) {
    if (links && mode != WriteMode.PATCH) {
      requireForeignKeys(
          given,
          mode == WriteMode.INSERT ? layout.requiredOnInsert : layout.requiredOnReplace,
          filled);
    }
    List<Map<String, Object>> rows = given;
    if (mode == WriteMode.INSERT && (!layout.updateOnly.isEmpty() || checks.in(given))) {
      rows = copies(given);
      fresh(rows, level.now());
    }
    if (!checks.in(rows)) {
      return;
    }
    if (!level.nests()) {
      if (links) {
        requireDepth(rows, level);
      }
      return;
    }
    checks.checkGiven(rows, mode, level, written, links);
  }

  /** Validates rows that are to be inserted. */
  void checkNew(List<Map<String, Object>> given) {
    List<Map<String, Object>> rows = copies(given);
    fresh(rows, 0);
    validate(rows, WriteMode.INSERT, false);
  }

  private void requireDepth(List<Map<String, Object>> rows, Level level) {
    if (level.nests()) {
      return;
    }
    for (Map<String, Object> row : rows) {
      for (AtTable.Relation relation : table.relations()) {
        if (row.containsKey(relation.name())) {
          throw RequestException.beyondDepth(relation.name(), level.depth());
        }
      }
    }
  }

  // ── Versions ──────────────────────────────────────────────────────────────

  /** Takes the version a client read out of its row: {@code {"$cas": {"version": 3}}}. */
  static Object takeCas(Map<String, Object> row, AtColumn version, String at) {
    if (!row.containsKey("$cas")) {
      return null;
    }
    if (version == null) {
      throw RequestException.invalidQuery(
          "$cas", "$cas operator: table has no @db.column.version; cannot use $cas");
    }
    String field = version.path();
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
    return integer(given.get(name), field, at);
  }

  static Object integer(Object value, String field, String at) {
    if (value instanceof Number n && Numbers.isIntegral(n)) {
      return n;
    }
    throw RequestException.invalidQuery(
        at + "$cas." + field, "$cas operator: value for \"" + field + "\" must be an integer");
  }

  /** {@code @db.writable.create} fields stay as inserted; one that finds the row may be there. */
  private void dropCreateOnly(Item item, ReadRules reads) {
    if (layout.createOnly.isEmpty()) {
      return;
    }
    Set<String> key;
    try {
      key = owned(item, keyOf(item.row, reads)).keySet();
    } catch (RequestException e) {
      key = Set.of();
    }
    Set<String> dropped = new HashSet<>(layout.createOnly);
    dropped.removeAll(key);
    item.row.keySet().removeAll(dropped);
  }

  // ── Validation ────────────────────────────────────────────────────────────

  void normalize(List<Map<String, Object>> rows, WriteMode mode) {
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

  /** {@code outermost}: rows inside the rows are counted, and refused when they are too deep. */
  private void validate(List<Map<String, Object>> rows, WriteMode mode, boolean outermost) {
    Validator validator = rules.get(mode).validator;
    for (int i = 0; i < rows.size(); i++) {
      String at = rows.size() > 1 ? "[" + i + "]." : "";
      List<ValidationError> found =
          validator.validate(rows.get(i), new WriteChecks.Pass(mode, at, outermost));
      if (!found.isEmpty()) {
        throw invalid(found, at);
      }
    }
  }

  private static ValidationException invalid(List<ValidationError> errors, String at) {
    return new ValidationException(
        at.isEmpty() ? errors : errors.stream().map(error -> error.at(at + error.path())).toList());
  }

  private void prepare(List<Item> items, WriteMode mode, Level level) {
    List<Map<String, Object>> rows = new ArrayList<>();
    items.forEach(item -> rows.add(item.row));
    if (level.depth() == 0) {
      normalize(rows, mode);
    }
    validate(rows, mode, level.depth() == 0);
    for (int i = 0; i < rows.size(); i++) {
      items.get(i).row = rows.get(i);
    }
  }

  /** The validator lets foreign keys be missing: a related row may be given instead. */
  private void requireForeignKeys(
      List<Map<String, Object>> rows, List<String> required, List<String> filled) {
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> row = rows.get(i);
      List<ValidationError> missing = new ArrayList<>();
      for (String path : required) {
        int dot = path.lastIndexOf('.');
        boolean asked = dot < 0 || Values.at(row, path.substring(0, dot)) instanceof Map;
        if (asked && !Values.has(row, path) && !filled.contains(path) && !checks.gives(row, path)) {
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

  private void address(Item item, ReadRules reads) {
    item.key = owned(item, keyOf(item.row, reads));
    item.filter = within(item.key, reads);
  }

  private static Map<String, Object> owned(Item item, Map<String, Object> key) {
    if (item.owner == null || !item.row.containsKey(item.owner)) {
      return key;
    }
    Map<String, Object> out = new LinkedHashMap<>(key);
    out.put(item.owner, item.row.get(item.owner));
    return out;
  }

  /** The filter for rows the client may see. */
  private static Map<String, Object> within(Map<String, Object> filter, ReadRules reads) {
    Map<String, Object> scope = reads.scope();
    return scope == null || scope.isEmpty() ? filter : Map.of("$and", List.of(filter, scope));
  }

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

  // ── Reads ─────────────────────────────────────────────────────────────────

  long count(Map<String, Object> filter) {
    table.gate().values(filter);
    return database.count(sql.count(filter));
  }

  /** Some fields of the rows that meet a filter, by path. */
  List<Map<String, Object>> find(
      List<String> fields, Map<String, Object> filter, ReadRules reads, String after) {
    table.gate().values(filter);
    List<AtColumn> columns = table.columns(fields);
    List<Map<String, Object>> out = new ArrayList<>();
    Sql select = sql.select(columns, within(filter, reads), after);
    for (Object[] cells : database.select(select, columns)) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (int i = 0; i < cells.length; i++) {
        row.put(fields.get(i), RowPlan.value(columns.get(i), cells[i]));
      }
      out.add(row);
    }
    return out;
  }

  /** The version of a row, or null when there is none. */
  Object versionOf(Item item) {
    item.key.forEach((path, value) -> table.columns().get(path).kinds().check(path, value));
    List<Object[]> found =
        database.select(
            sql.select(List.of(version), item.filter, " LIMIT 1"), List.of(version));
    return found.isEmpty() ? null : found.get(0)[0];
  }

  private List<Map<String, Object>> keysOf(Map<String, Object> filter, String after) {
    return database.select(sql.select(sql.keys(), filter, " LIMIT 1" + after), sql.keys()).stream()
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
}
