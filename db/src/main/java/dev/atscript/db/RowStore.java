package dev.atscript.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Stores the rows of one table, and reads what a write has to know of them. */
abstract class RowStore {
  /** What is to become of a stored row. */
  interface Change {
    /** Counts the version up as well. */
    void bump(AtColumn version);
  }

  /** How many rows were changed; {@code keys} finds them, when it was asked for. */
  record Applied(long count, long modified, List<Map<String, Object>> keys) {}

  final AtTable table;

  /** The columns of the primary key. */
  final List<AtColumn> keys;

  RowStore(AtTable table) {
    this.table = table;
    this.keys = table.primaryKey().stream().map(table.columns()::get).toList();
  }

  static RowStore of(AtTable table, Database database) {
    Database store = OwnedDatabase.store(database);
    Supplier<RowOwner> owner = OwnedDatabase.owner(database);
    RowStore rows =
        store instanceof MongoDatabase mongo
            ? new MongoStore(table, mongo, owner)
            : new SqlStore(table, store, owner);
    return table.owned() ? new OwnedStore(rows, owner) : rows;
  }

  /** The conditions of a filter that all have to hold, one by one. */
  static List<Map<String, Object>> parts(Map<String, Object> filter) {
    List<Map<String, Object>> out = new ArrayList<>();
    filter.forEach(
        (name, value) -> {
          if (name.equals("$and")) {
            ((List<?>) value).forEach(one -> out.addAll(parts(Values.object(one))));
          } else {
            Map<String, Object> part = new LinkedHashMap<>();
            part.put(name, value);
            out.add(part);
          }
        });
    return out;
  }

  /** Whether a transaction may run its work several times. */
  boolean repeats() {
    return false;
  }

  /** Refuses new rows with values the database has no way to hold, before anything is looked up. */
  void checkValues(List<Map<String, Object>> rows) {}

  /**
   * Inserts rows and gives their ids, as clients have them.
   *
   * @param ignore leaves out rows whose key is taken, with {@link InsertIgnoring#CONFLICT} for their
   *     id; needs a transaction for several rows
   */
  abstract List<Object> insert(List<Map<String, Object>> rows, boolean ignore);

  /** A row in place of the stored one, but for the fields that are {@code left}. */
  abstract Change replace(Map<String, Object> row, Set<String> left);

  /** The changes of a patch; {@code arrays} are the lists its operators came to. */
  abstract Change patch(RowPatch patch, Map<String, List<Object>> arrays);

  /**
   * Changes one row of a filter.
   *
   * @param expected the version it has to have still, or null for any
   */
  abstract Applied apply(
      Change change, Map<String, Object> filter, AtColumn version, Object expected,
      boolean returnKeys);

  /** Changes all rows of a filter. */
  abstract Applied applyAll(Change change, Map<String, Object> filter);

  /**
   * The keys of the rows of a filter, as {@link #filter} takes them. Where the database can, nobody
   * else may change the rows until the transaction ends.
   *
   * @param limit null for all
   */
  abstract List<Object[]> pick(Map<String, Object> filter, List<Sorting.Key> order, Long limit);

  /** Removes one row of a filter. */
  abstract long remove(Map<String, Object> filter);

  abstract long removeAll(Map<String, Object> filter);

  abstract long count(Map<String, Object> filter);

  /**
   * The values of some columns, a list for each row.
   *
   * @param one only of the first row
   * @param locked nobody else may change the rows until the transaction ends
   */
  abstract List<Object[]> find(
      List<AtColumn> columns, Map<String, Object> filter, boolean one, boolean locked);

  /** A value {@link #find} gives, as clients have it. */
  abstract Object value(AtColumn column, Object cell);

  /** Finds a row again by the values of its key. */
  final Map<String, Object> filter(Object[] cells) {
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    for (int i = 0; i < cells.length; i++) {
      out.put(keys.get(i).path(), cells[i]);
    }
    return out;
  }
}
