package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.Normalizer;
import dev.atscript.Undefined;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.Validator;
import java.util.ArrayList;
import java.util.Arrays;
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
import java.util.stream.Collectors;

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
    /** The {@code _id} the row was read with, where the model has none; null for none. */
    Object id;
    /** The version the client read, or null. */
    Object expected;
    /** The fields that say which row it is. */
    Map<String, Object> key;
    /** The key, and that the client may see the row. */
    Map<String, Object> filter;
    /** Whether the filter says more than the key: another write may move the row out of it. */
    boolean scoped;
    /** The field that refers to the row it is changed through, or null. */
    String owner;
    /** It was there when the request was checked: it is a conflict when it is gone. */
    boolean strict;
    /** The fields that are left as they are stored. */
    Set<String> left = Set.of();
    /** What the results of the operators of a patch have to keep, or null. */
    OpLimits limits;

    /**
     * Leaves fields as they are stored unless the row has them; an object as a whole that the row does
     * not have. (null is a value: nothing in it is left)
     */
    void leave(Set<String> fields) {
      left = new HashSet<>();
      for (String path : fields) {
        String missing = missing(path);
        if (missing != null) {
          left.add(missing);
        }
      }
    }

    /** The outermost part of a path that the row does not have, or null. */
    private String missing(String path) {
      Map<?, ?> at = row;
      for (int from = 0; ; ) {
        int dot = path.indexOf('.', from);
        String name = dot < 0 ? path.substring(from) : path.substring(from, dot);
        if (!at.containsKey(name)) {
          return dot < 0 ? path : path.substring(0, dot);
        }
        if (dot < 0 || !(at.get(name) instanceof Map<?, ?> inner)) {
          return null;
        }
        at = inner;
        from = dot + 1;
      }
    }

    /** Those still left: a row it refers to may have set one. */
    Set<String> stays() {
      return left.stream().anyMatch(path -> Values.has(row, path))
          ? left.stream().filter(path -> !Values.has(row, path)).collect(Collectors.toSet())
          : left;
    }

    /** The same with a row of its own. */
    Item copy() {
      Item out = new Item();
      out.at = at;
      out.row = Values.object(Values.copy(row));
      out.id = id;
      out.expected = expected;
      out.key = key;
      out.filter = filter;
      out.scoped = scoped;
      out.owner = owner;
      out.strict = strict;
      out.left = left;
      return out;
    }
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
  private final ServerValues values;
  private final OwnedValues owned;
  private final WriteLayout layout;
  private final RowKeys keys;
  private final RowStore store;
  private final References references;
  final WriteErrors errors;
  private final AtColumn version;
  private final boolean normalizes;

  /** Whether rows are read with an {@code _id} that the model does not have. */
  private final boolean addsId;

  private final Map<WriteMode, Rule> rules = new EnumMap<>(WriteMode.class);
  private final RelatedChecks checks;
  private final RelatedRows related;
  private final RowWriters writers;

  RowWriter(AtTable table, RowWriters writers) {
    this.table = table;
    this.writers = writers;
    this.values = new ServerValues(table, writers.uuids);
    this.owned = new OwnedValues(table, writers.owner);
    this.layout = table.writes();
    this.keys = writers.own ? RowKeys.own(table) : new RowKeys(table);
    this.store = RowStore.of(table, writers.database);
    this.references = new References(table, store, writers);
    this.errors = new WriteErrors(table);
    this.version =
        table.versionColumn() == null ? null : table.columns().get(table.versionColumn());
    this.normalizes = Normalizer.hasNormalizers(table.type());
    this.addsId =
        table.dialect().documents()
            && table.columns().containsKey("_id")
            && table.type().prop("_id") == null;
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

  RowStore store() {
    return store;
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
    validate(rows, WriteMode.INSERT, level.depth() == 0, null);
    requireForeignKeys(rows, layout.requiredOnInsert, null);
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
            return stored(rows, ignore);
          }
          RelatedChecks.Plan plan = checks.planInsert(rows, level, null);
          checks.check(rows, WriteMode.INSERT, level, null, true);
          related.insertTo(rows, level);
          Stored stored = stored(rows, ignore);
          related.insertRest(stored.without(InsertIgnoring.CONFLICT), level, plan);
          return stored;
        });
  }

  private Stored stored(List<Map<String, Object>> rows, boolean ignore) {
    store.checkValues(rows);
    references.check(rows, Set.of());
    return new Stored(store.insert(rows, ignore), rows);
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
    }
    owned.fill(rows, false);
    rows.forEach(row -> values.fillIn(row, now, false));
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
    items.forEach(item -> dropCreateOnly(item, level.reads()));
    owned.fill(rowsOf(items), false);
    for (Item item : items) {
      values.fillIn(item.row, level.now(), true);
      // (nor is a field that stays filled in)
      item.left.forEach(path -> Values.remove(item.row, path));
      values.stamp(item.row, level.now());
      layout.now.forEach(
          path -> {
            if (path.indexOf('.') < 0) {
              item.row.put(path, level.now());
            }
          });
    }
    takeIds(items);
    prepare(items, WriteMode.REPLACE, level);
    requireForeignKeys(
        rowsOf(items),
        layout.requiredOnReplace,
        items.stream().map(item -> item.left).toList());
    for (Item item : items) {
      values.dropIgnored(item.row);
      address(item, level.reads());
    }
  }

  Changed replace(List<Item> items, Level level, boolean returnKeys) {
    return errors.writing(
        () -> {
          Statement statement = item -> store.replace(item.row, item.stays());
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
    items.forEach(item -> dropCreateOnly(item, level.reads()));
    owned.fill(rowsOf(items), true);
    for (Item item : items) {
      values.stamp(item.row, level.now());
      item.row.keySet().removeIf(name -> layout.now.contains(name));
    }
    takeIds(items);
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
    errors.removing(() -> references.remove(within(filter, reads), false));
  }

  long remove(Map<String, Object> key, ReadRules reads) {
    return errors.removing(() -> references.remove(within(key, reads), true));
  }

  References references() {
    return references;
  }

  /** Waits for others who write a row, and keeps them from it until the transaction ends. */
  void lock(Map<String, Object> key) {
    store.find(store.keys, key, true, true);
  }

  // ── Many rows at once, for the application ────────────────────────────────

  /**
   * Which rows of a filter to write: all, or the first of an order.
   *
   * @param limit null for all
   */
  record Some(Map<String, Object> filter, List<Sorting.Key> order, Long limit) {}

  /** Makes a patch ready that is not for one row. */
  Item prepareMany(Map<String, Object> patch, Level level) {
    if (patch.containsKey("$cas")) {
      throw RequestException.invalidQuery(
          "$cas", "A version is of one row: it cannot be given for many");
    }
    for (AtTable.Relation relation : table.relations()) {
      if (patch.containsKey(relation.name())) {
        throw RequestException.unsupported(
            relation.name(), "Related rows cannot be written with many rows at once");
      }
    }
    Item item = new Item();
    item.at = "";
    item.row = patch;
    patch.keySet().removeAll(layout.createOnly);
    owned.fill(List.of(patch), true);
    owned.drop(patch);
    values.stamp(patch, level.now());
    patch.keySet().removeIf(name -> layout.now.contains(name));
    prepare(List.of(item), WriteMode.PATCH, level);
    values.dropIgnored(item.row);
    values.dropEmpty(item.row);
    refuseSealedChanges(item.row);
    if (version != null && item.row.containsKey(version.path())) {
      throw RequestException.versionWrite(version.path());
    }
    item.row.keySet().removeIf(this::derived);
    item.row.keySet().removeAll(layout.insertOnly);
    return item;
  }

  /** Whether changing many rows takes several statements. */
  boolean picks(Item item, Some some) {
    return some.limit != null || !new RowPatch(table, item.row).arrays.isEmpty();
  }

  /** Whether the rows are looked at before they are changed. */
  boolean limits(Item item) {
    return OpLimits.of(table, new RowPatch(table, item.row)) != null;
  }

  /** Changes rows alike. Needs a transaction when it {@link #picks} them or {@link #limits} them. */
  RowStore.Applied updateMany(Item item, Some some, Level level) {
    return errors.writing(
        () -> {
          item.filter = some.filter;
          requireSecrets(item);
          references.check(List.of(item.row), Set.of());
          RowPatch patch = new RowPatch(table, item.row);
          if (patch.isEmpty()) {
            long there = store.count(some.filter);
            return new RowStore.Applied(
                some.limit == null ? there : Math.min(there, some.limit), 0, List.of());
          }
          Function<Map<String, Object>, RowStore.Applied> write =
              patch.arrays.isEmpty()
                  ? filter -> store.applyAll(changeOf(item, level), filter)
                  // (each row has lists of its own)
                  : filter -> {
                    RowStore.Applied out = NOTHING;
                    for (Object[] key : store.pick(filter, List.of(), null)) {
                      Item one = item.copy();
                      one.filter = store.filter(key);
                      out =
                          plus(out, store.apply(changeOf(one, level), one.filter, null, null, false));
                    }
                    return out;
                  };
          OpLimits limits = OpLimits.of(table, patch);
          return written(
              some, limits == null ? write : filter -> within(filter, limits, write));
        });
  }

  private RowStore.Change changeOf(Item item, Level level) {
    RowPatch patch = new RowPatch(table, item.row);
    stamp(patch, level.now());
    RowStore.Change change = store.patch(patch, lists(item, patch));
    if (version != null && !RowPatch.exempt(table, item.row)) {
      change.bump(version);
    }
    return change;
  }

  /** Removes rows, and sees to those that refer to them. Needs a transaction for a limit. */
  long removeMany(Some some) {
    return errors.removing(
        () ->
            written(
                    some,
                    filter -> new RowStore.Applied(references.remove(filter, false), 0, List.of()))
                .count());
  }

  /**
   * Counts the versions of rows up, each of which has to have still the one its filter names.
   *
   * @param keys filters of one row each
   * @param all refuses to change any when one is not found
   */
  RowStore.Applied touch(List<Map<String, Object>> keys, boolean all, Level level) {
    if (all) {
      long there = 0;
      for (int from = 0; from < keys.size(); from += KEYS) {
        there += store.count(Map.of("$or", keys.subList(from, Math.min(keys.size(), from + KEYS))));
      }
      requireAll(there, keys.size());
    }
    RowStore.Applied out = NOTHING;
    for (int from = 0; from < keys.size(); from += KEYS) {
      RowPatch patch = new RowPatch(table, Map.of());
      stamp(patch, level.now());
      RowStore.Change change = store.patch(patch, Map.of());
      change.bump(version);
      out =
          plus(
              out,
              store.applyAll(
                  change, Map.of("$or", keys.subList(from, Math.min(keys.size(), from + KEYS)))));
    }
    if (all) {
      requireAll(out.count(), keys.size());
    }
    return out;
  }

  private static void requireAll(long found, int of) {
    if (found < of) {
      String message =
          "touchMany: " + found + " of " + of + " rows matched — stale or missing rows";
      throw RequestException.conflict(
          "CAS_MISMATCH", List.of(RequestException.entry("$cas", message, null, null)));
    }
  }

  /** How many keys one statement names. */
  private static final int KEYS = 500;

  /** How often other rows are picked when somebody else was faster with all of them. */
  private static final int PICKS = 4;

  private static final RowStore.Applied NOTHING = new RowStore.Applied(0, 0, List.of());

  private static RowStore.Applied plus(RowStore.Applied one, RowStore.Applied other) {
    return new RowStore.Applied(
        one.count() + other.count(), one.modified() + other.modified(), List.of());
  }

  /** Writes all rows of a filter, or those of a limit. None written says that none matches. */
  private RowStore.Applied written(Some some, Function<Map<String, Object>, RowStore.Applied> write) {
    if (some.limit == null) {
      return write.apply(some.filter);
    }
    for (int i = 0; i < PICKS; i++) {
      List<List<Object>> keys =
          store.pick(some.filter, some.order, some.limit).stream().map(Arrays::asList).toList();
      RowStore.Applied out = NOTHING;
      for (int from = 0; from < keys.size(); from += KEYS) {
        Map<String, Object> picked =
            References.any(
                table.primaryKey(), keys.subList(from, Math.min(keys.size(), from + KEYS)));
        out = plus(out, write.apply(Map.of("$and", List.of(some.filter, picked))));
      }
      if (keys.isEmpty() || out.count() > 0) {
        return out;
      }
    }
    throw RequestException.busy(
        "SERIALIZATION_FAILURE", "Other writes were faster with all rows that were picked, retry");
  }

  /** Sets fields of rows that refer to others which are removed. */
  void changeAll(Map<String, Object> values, Map<String, Object> filter, long now) {
    RowPatch patch = new RowPatch(table, values);
    stamp(patch, now);
    RowStore.Change change = store.patch(patch, Map.of());
    if (version != null && !RowPatch.exempt(table, values)) {
      change.bump(version);
    }
    store.applyAll(change, filter);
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
            false);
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
        List<Map<String, Object>> own = find(read, items.get(i).filter, ReadRules.ALL, true);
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

  /** What rows, or the changes of rows, refer to by the fields they set. */
  List<WriteRules.Referred> referred(List<Map<String, Object>> rows, List<Item> items) {
    List<WriteRules.Referred> out = new ArrayList<>();
    for (WriteLayout.ForeignKey key : layout.foreignKeys) {
      List<Refers> values = new ArrayList<>();
      for (int i = 0; i < rows.size(); i++) {
        Map<String, Object> row = rows.get(i);
        long set = key.fields().stream().filter(field -> Values.has(row, field)).count();
        if (set == 0) {
          continue;
        }
        Map<String, Object> rest = Map.of();
        if (set < key.fields().size() && i < items.size()) {
          List<Map<String, Object>> found =
              find(key.fields(), items.get(i).filter, ReadRules.ALL, true);
          rest = found.isEmpty() ? Map.of() : found.get(0);
        }
        List<Object> value = new ArrayList<>();
        for (String field : key.fields()) {
          value.add(Values.has(row, field) ? Values.at(row, field) : rest.get(field));
        }
        if (!value.contains(null)) {
          values.add(new Refers(i < items.size() ? items.get(i) : null, value));
        }
      }
      if (!values.isEmpty()) {
        out.add(new Referred(key, values));
      }
    }
    return out;
  }

  /** What a row refers to by one key; {@code item} is null for one that is inserted. */
  private record Refers(Item item, List<Object> value) {}

  private final class Referred implements WriteRules.Referred {
    private final WriteLayout.ForeignKey key;
    private final List<Refers> rows;
    private final List<List<Object>> values;

    Referred(WriteLayout.ForeignKey key, List<Refers> rows) {
      this.key = key;
      this.rows = rows;
      Map<String, List<Object>> different = new LinkedHashMap<>();
      rows.forEach(row -> different.putIfAbsent(Values.canonical(row.value()), row.value()));
      this.values = List.copyOf(different.values());
    }

    @Override
    public WriteRules.Referred changed() {
      return new Referred(key, rows.stream().filter(row -> !stored(row)).toList());
    }

    private boolean stored(Refers row) {
      if (row.item() == null || writesRelated(row.item().row)) {
        return false;
      }
      List<Map<String, Object>> found = find(key.fields(), row.item().filter, ReadRules.ALL, true);
      return !found.isEmpty()
          && Values.canonical(key.fields().stream().map(field -> Values.at(found.get(0), field)).toList())
              .equals(Values.canonical(row.value()));
    }

    /** Whether a row has the one it refers to in it: then the write is about that one too. */
    private boolean writesRelated(Map<String, Object> row) {
      return table.relations().stream()
          .anyMatch(
              relation ->
                  relation.direction().equals("to")
                      && relation.local().equals(key.fields())
                      && row.get(relation.name()) instanceof Map);
    }

    @Override
    public List<String> fields() {
      return key.fields();
    }

    @Override
    public AtTable table() {
      return key.type() == null ? null : table.linked(key.type());
    }

    @Override
    public int count() {
      return values.size();
    }

    @Override
    public long matching(Map<String, Object> condition) {
      if (values.stream().flatMap(List::stream).anyMatch(v -> v instanceof Map || v instanceof List)) {
        // (a change of the stored value: which row it leads to is not known before)
        return 0;
      }
      AtTable target = table();
      Map<String, Object> scope = target.gate().scope(condition);
      Map<String, Object> any = References.any(key.refers(), values);
      // (a value the target cannot hold is that of no row)
      target.gate().values(any);
      return references.count(
          target, scope.isEmpty() ? any : Map.of("$and", List.of(any, scope)));
    }
  }

  private interface Statement {
    /** The changes of a row, or null for none. */
    RowStore.Change of(Item item);
  }

  /** {@code needed}: rows whose related rows are written already. */
  private Changed change(
      List<Item> items, boolean whole, boolean returnKeys, boolean[] needed, Statement statement) {
    references.check(rowsOf(items), Set.of());
    boolean[] matched = new boolean[items.size()];
    long modified = 0;
    List<Map<String, Object>> stored = new ArrayList<>();
    for (int i = 0; i < matched.length; i++) {
      Item item = items.get(i);
      if (version != null && item.row.containsKey(version.path())) {
        throw RequestException.versionWrite(version.path());
      }
      RowStore.Change update = statement.of(item);
      if (update == null) {
        // (nothing to write, but the client learns whether there is such a row; it stays within reach
        // while its related rows are written)
        boolean locked = item.scoped && writers.database.inTransaction();
        List<Object[]> found =
            returnKeys || locked ? store.find(store.keys, item.filter, true, locked) : List.of();
        matched[i] = returnKeys || locked ? !found.isEmpty() : store.count(item.filter) > 0;
        if (returnKeys) {
          found.forEach(cells -> stored.add(store.filter(cells)));
        }
      } else {
        boolean bumps =
            version != null
                && (whole || item.expected != null || !RowPatch.exempt(table, item.row));
        if (bumps) {
          update.bump(version);
        }
        RowStore.Applied applied =
            item.limits == null
                ? store.apply(update, item.filter, version, item.expected, returnKeys)
                : within(update, item, returnKeys);
        stored.addAll(applied.keys());
        matched[i] = applied.count() > 0;
        modified += applied.modified();
      }
      if (!matched[i] && (item.strict || needed != null && needed[i])) {
        throw changedMeanwhile();
      }
    }
    return new Changed(matched, modified, stored);
  }

  private static RequestException changedMeanwhile() {
    String message = "The record changed during the write — nothing was written, retry";
    return RequestException.conflict(
        "CONFLICT", List.of(RequestException.entry("", message, null, null)));
  }

  /**
   * Changes one row if the results of its operators keep their limits. These are part of the statement
   * that writes the row: two writes at the same time do not pass a limit together.
   */
  private RowStore.Applied within(RowStore.Change update, Item item, boolean returnKeys) {
    Map<String, Object> filter =
        item.expected == null
            ? item.filter
            : Map.of("$and", List.of(item.filter, Map.of(version.path(), item.expected)));
    List<Map<String, Object>> found =
        returnKeys
            ? store.find(store.keys, filter, true, true).stream().map(store::filter).toList()
            : List.of();
    RowStore.Applied out = store.applyAll(update, item.limits.within(filter));
    if (out.count() == 0) {
      boolean there;
      try {
        there = item.limits.refuse(store, filter);
      } catch (ValidationException e) {
        throw invalid(e.errors(), item.at);
      }
      if (there) {
        throw changedMeanwhile();
      }
      return out;
    }
    return new RowStore.Applied(out.count(), out.modified(), found);
  }

  /** Changes the rows of a filter, or none if a result would leave its limits. Needs a transaction. */
  private RowStore.Applied within(
      Map<String, Object> filter,
      OpLimits limits,
      Function<Map<String, Object>, RowStore.Applied> write) {
    Map<String, Object> beyond = limits.beyond(filter);
    long there = store.count(filter);
    if (limits.refuse(store, beyond)) {
      throw changedMeanwhile();
    }
    RowStore.Applied out = write.apply(limits.within(filter));
    if (out.count() < there && limits.any(store, beyond)) {
      throw changedMeanwhile();
    }
    return out;
  }

  /** Whether a patch builds on stored values, which must not change in between. */
  boolean readsFirst(Item item) {
    return !layout.secrets.isEmpty()
        || layout.arrays.stream().anyMatch(path -> Values.at(item.row, path) instanceof Map);
  }

  private RowStore.Change patch(Item item, long now) {
    Map<String, Object> row = item.row;
    table.relations().forEach(relation -> row.remove(relation.name()));
    row.keySet().removeAll(item.key.keySet());
    row.keySet().removeIf(this::derived);
    row.keySet().removeAll(layout.insertOnly);
    owned.leaveOut(row);
    RowPatch patch = new RowPatch(table, row);
    if (patch.isEmpty() && item.expected == null) {
      return null;
    }
    item.limits = OpLimits.of(table, patch);
    stamp(patch, now);
    return store.patch(patch, lists(item, patch));
  }

  private void stamp(RowPatch patch, long now) {
    for (String path : layout.now) {
      if (path.indexOf('.') < 0) {
        patch.values.put(path, now);
      }
    }
    layout.count.forEach(path -> patch.ops.put(path, new Values.FieldOp(false, 1)));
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
    List<Object[]> found = store.find(columns, item.filter, true, true);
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
          Collections.nCopies(given.size(), Set.copyOf(filled)));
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

  /** Checks rows that are to be inserted; those they refer to may be yet to come. */
  void checkNew(List<Map<String, Object>> given, Set<AtTable> written) {
    List<Map<String, Object>> rows = copies(given);
    fresh(rows, 0);
    validate(rows, WriteMode.INSERT, false, null);
    errors.writing(
        () -> {
          store.checkValues(rows);
          references.check(rows, written);
          return null;
        });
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
      key = through(item, keyOf(item.row, reads)).keySet();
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
  private void validate(
      List<Map<String, Object>> rows, WriteMode mode, boolean outermost, List<Item> items) {
    Validator validator = rules.get(mode).validator;
    for (int i = 0; i < rows.size(); i++) {
      String at = rows.size() > 1 ? "[" + i + "]." : "";
      List<ValidationError> found =
          validator.validate(
              rows.get(i),
              new WriteChecks.Pass(
                  mode,
                  at,
                  outermost,
                  items == null ? Set.of() : items.get(i).left,
                  OwnedValues.bound(writers.owner)));
      if (!found.isEmpty()) {
        throw invalid(found, at);
      }
    }
  }

  private static ValidationException invalid(List<ValidationError> errors, String at) {
    return new ValidationException(
        at.isEmpty() ? errors : errors.stream().map(error -> error.at(at + error.path())).toList());
  }

  /** A row that is written back as it was read may have an {@code _id}: it only names the row. */
  private void takeIds(List<Item> items) {
    if (addsId) {
      items.forEach(item -> item.id = item.row.remove("_id"));
    }
  }

  private void prepare(List<Item> items, WriteMode mode, Level level) {
    List<Map<String, Object>> rows = new ArrayList<>();
    items.forEach(item -> rows.add(item.row));
    if (level.depth() == 0) {
      normalize(rows, mode);
    }
    validate(rows, mode, level.depth() == 0, items);
    for (int i = 0; i < rows.size(); i++) {
      items.get(i).row = rows.get(i);
    }
  }

  /**
   * The validator lets foreign keys be missing: a related row may be given instead.
   *
   * @param filled for each row the fields that need not be there, or null
   */
  private void requireForeignKeys(
      List<Map<String, Object>> rows, List<String> required, List<Set<String>> filled) {
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> row = rows.get(i);
      List<ValidationError> missing = new ArrayList<>();
      for (String path : required) {
        int dot = path.lastIndexOf('.');
        boolean asked = dot < 0 || Values.at(row, path.substring(0, dot)) instanceof Map;
        if (asked
            && !Values.has(row, path)
            && (filled == null || !filled.get(i).contains(path))
            && !owned.gives(path)
            && !checks.gives(row, path)) {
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
      if (store.count(Map.of("$and", List.of(item.filter, none))) > 0) {
        throw invalid(List.of(required(path)), item.at);
      }
    }
  }

  // ── Keys ──────────────────────────────────────────────────────────────────

  private void address(Item item, ReadRules reads) {
    Map<String, Object> row = item.row;
    if (item.id != null) {
      row = new LinkedHashMap<>(row);
      row.put("_id", item.id);
    }
    item.key = through(item, keyOf(row, reads));
    Map<String, Object> key = owned.named(item.key, row);
    item.filter = within(key, reads);
    item.scoped = item.filter != key;
  }

  private static Map<String, Object> through(Item item, Map<String, Object> key) {
    if (item.owner == null || !item.row.containsKey(item.owner)) {
      return key;
    }
    Map<String, Object> out = new LinkedHashMap<>(key);
    out.put(item.owner, item.row.get(item.owner));
    return out;
  }

  /** The filter for rows the client may see. */
  private Map<String, Object> within(Map<String, Object> filter, ReadRules reads) {
    Map<String, Object> scope = table.gate().scope(reads);
    return scope == null || scope.isEmpty() ? filter : Map.of("$and", List.of(filter, scope));
  }

  /** The filter for the one row a body is about: by primary key, else by a unique index. */
  private Map<String, Object> keyOf(Map<String, Object> given, ReadRules reads) {
    Map<String, Object> row = owned.whole(given);
    // (a primary key to be counted up is no key, and no other key is asked then)
    if (table.primaryKey().stream().anyMatch(field -> Values.fieldOp(row.get(field)) != null)) {
      throw missingKey(row);
    }
    List<AtTable.RowId> ids = new ArrayList<>(keys.visible(reads));
    // (a key of one field goes before one of several, and that of the document before others)
    ids.sort(
        Comparator.comparingInt(
            id ->
                id.primary()
                    ? 0
                    : id.fields().size() > 1 ? 3 : id.fields().get(0).equals("_id") ? 1 : 2));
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
          if (addsId && field.equals("_id")) {
            MongoValues.checkId(value);
          }
        }
        out.put(field, value);
      }
      if (out != null) {
        return out;
      }
    }
    throw missingKey(row);
  }

  private RequestException missingKey(Map<String, Object> row) {
    List<String> key = table.primaryKey();
    if (key.isEmpty()) {
      return RequestException.invalidQuery("", "No primary key defined — cannot extract filter");
    }
    String missing =
        key.stream()
            .filter(field -> row.get(field) == null || Values.fieldOp(row.get(field)) != null)
            .findFirst()
            .orElse(key.get(0));
    return RequestException.invalidQuery(
        missing, "Missing primary key field \"" + missing + "\" in payload");
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  long count(Map<String, Object> filter) {
    table.gate().values(filter);
    return store.count(filter);
  }

  /** Some fields of the rows that meet a filter, by path. */
  List<Map<String, Object>> find(
      List<String> fields, Map<String, Object> filter, ReadRules reads, boolean one) {
    table.gate().values(filter);
    List<AtColumn> columns = table.columns(fields);
    List<Map<String, Object>> out = new ArrayList<>();
    for (Object[] cells : store.find(columns, within(filter, reads), one, false)) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (int i = 0; i < cells.length; i++) {
        row.put(fields.get(i), store.value(columns.get(i), cells[i]));
      }
      out.add(row);
    }
    return out;
  }

  /** The version of a row, or null when there is none. */
  Object versionOf(Item item) {
    item.key.forEach((path, value) -> table.columns().get(path).kinds().check(path, value));
    List<Object[]> found = store.find(List.of(version), item.filter, true, false);
    return found.isEmpty() ? null : found.get(0)[0];
  }
}
