package dev.atscript.db;

import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.db.TextSearch.Search;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;

/** Reads rows of one table. */
abstract class RowSource {
  /**
   * Rows for clients, with the cells they were made of: one for each of {@code columns}.
   *
   * @param of makes rows of some of the columns only, by their places
   */
  record Found(
      AtTable table,
      List<AtColumn> columns,
      List<Object[]> cells,
      List<Map<String, Object>> rows,
      Function<int[], List<Map<String, Object>>> of) {

    /** The values of some fields of row {@code i}; null when one of them has none. */
    List<Object> key(int[] at, int i) {
      List<Object> out = new ArrayList<>(at.length);
      for (int cell : at) {
        Object value = RowPlan.value(columns.get(cell), cells.get(i)[cell]);
        if (value == null) {
          return null;
        }
        // (1 and 1.0 are the same number)
        out.add(
            value instanceof Number n && !(value instanceof Double) ? (Object) n.longValue() : value);
      }
      return out;
    }

    int[] at(List<AtColumn> key) {
      return key.stream().mapToInt(columns::indexOf).toArray();
    }

    /** Some of the rows. */
    Found only(List<Integer> kept) {
      return new Found(
          table,
          columns,
          kept.stream().map(cells::get).toList(),
          kept.stream().map(rows::get).toList(),
          places -> {
            List<Map<String, Object>> all = of.apply(places);
            return kept.stream().map(all::get).toList();
          });
    }
  }

  /**
   * The rows of a request.
   *
   * @param where the condition, but for what is searched for
   * @param best whether the best rows of the search come first, whatever {@code order} says
   * @param excerpt null for none
   */
  record Page(Search search, Condition where, List<Key> order, boolean best, Excerpt excerpt) {}

  final AtTable table;
  final Database database;

  /** Whose rows are asked for, also of the tables that relations lead to. */
  final Supplier<RowOwner> owner;

  final FieldGate gate;
  final Selection selection;
  final Sorting sorting;

  RowSource(AtTable table, Database database, Supplier<RowOwner> owner) {
    this.table = table;
    this.database = database;
    this.owner = owner;
    this.gate = table.gate();
    this.selection = new Selection(table);
    this.sorting = new Sorting(table);
  }

  static RowSource of(AtTable table, Database database) {
    Database store = OwnedDatabase.store(database);
    Supplier<RowOwner> owner = OwnedDatabase.owner(database);
    RowSource rows =
        table.dialect().documents()
            ? new MongoRows(table, (MongoDatabase) store, owner)
            : new SqlRows(table, store, owner);
    return table.owned() ? new OwnedRows(rows) : rows;
  }

  /** Refuses a filter with values its fields cannot have, or on related rows of nobody known. */
  final void values(Map<?, ?> filter) {
    gate.values(filter, owner);
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  /** The condition of a client, within the rows the rules show. */
  final Condition where(Map<String, Object> filter, ReadRules rules) {
    return where(filter, rules, gate.scope(rules));
  }

  /** A condition of the application itself, which sees all; null for none. */
  final Condition within(Map<String, Object> scope) {
    if (scope == null || scope.isEmpty()) {
      return Condition.ALL;
    }
    return where(gate.scope(scope), ReadRules.ALL, null);
  }

  /**
   * The rows that meet the filter of a client and {@code scope}. The rules say which related rows
   * the filter of the client sees; {@code scope} is one of them and sees all.
   */
  abstract Condition where(Map<String, Object> filter, ReadRules rules, Map<String, Object> scope);

  /** The rows of {@code where} that a search finds. */
  abstract Condition found(Search search, Condition where);

  /** The rows that hold one of {@code keys}, each the values of {@code columns}, as stored. */
  abstract Condition matching(List<AtColumn> columns, List<List<Object>> keys);

  // ── Rows ──────────────────────────────────────────────────────────────────

  abstract long count(Condition where);

  /** The number of rows {@link #near} gives; {@code reach} is how many it could at most. */
  abstract long count(Condition where, Ranking near, long reach);

  /** The rows with the columns of {@code shown}. {@code keys} are read too, to join other rows by. */
  abstract Found find(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, List<Key> order, Long limit,
      Long skip);

  /** As the other one, with an excerpt of a field in each row as {@code $snippet}. */
  abstract Found find(
      List<AtColumn> shown, List<AtColumn> keys, Page page, Long limit, Long skip);

  /**
   * The nearest rows, each told how near it is.
   *
   * @param order another one for these rows; SQL databases always give the nearest first
   */
  abstract Found near(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, Ranking near, List<Key> order,
      long limit, Long skip);

  /** As {@link #find}, with the limits for each group of rows that share the values of {@code by}. */
  abstract Found findOfEach(
      List<AtColumn> by, List<AtColumn> shown, List<AtColumn> keys, Condition where,
      List<Key> order, Long limit, Long skip);

  // ── Totals ────────────────────────────────────────────────────────────────

  /** Refuses a time zone the database does not know. */
  abstract void checkZone(String zone);

  /**
   * The totals of the rows of {@code where}, or with {@code count} their number; of these again
   * those of {@code outer}, unless it is null.
   */
  abstract List<Map<String, Object>> totals(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count);

  static List<AtColumn> with(List<AtColumn> shown, List<AtColumn> keys) {
    Set<AtColumn> known = new HashSet<>(shown);
    List<AtColumn> out = null;
    for (AtColumn key : keys) {
      if (known.add(key)) {
        out = out == null ? new ArrayList<>(shown) : out;
        out.add(key);
      }
    }
    return out == null ? shown : out;
  }
}
