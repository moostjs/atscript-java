package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Reads rows of one table. */
final class RowSource {
  /** Numbers the related rows of each row; not shown. */
  private static final String NUMBER = Sql.quote("__atscript_rn");

  /** Rows for clients, with the cells they were made of: one for each of {@code columns}. */
  record Found(
      AtTable table, List<AtColumn> columns, List<Object[]> cells, List<Map<String, Object>> rows) {

    /** The values of some fields of row {@code i}; null when one of them has none. */
    List<Object> key(int[] at, int i) {
      List<Object> out = new ArrayList<>(at.length);
      for (int cell : at) {
        Object value = RowPlan.value(columns.get(cell), cells.get(i)[cell], table.view());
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
          kept.stream().map(rows::get).toList());
    }
  }

  final AtTable table;
  final FieldGate gate;
  final Selection selection;
  final Sorting sorting;
  private final Database database;
  private final String from;

  RowSource(AtTable table, Database database) {
    this.table = table;
    this.database = database;
    this.gate = table.gate();
    this.selection = new Selection(table);
    this.sorting = new Sorting(table);
    this.from = " FROM " + table.quoted() + " WHERE ";
  }

  /** Why the rows of a table cannot be read yet, or null. */
  static String problem(AtTable table) {
    for (AtColumn column : table.columns().values()) {
      if (column.encrypted()) {
        return table.name() + "." + column.path() + ": @db.encrypted fields cannot be read yet";
      }
    }
    return table.hostFields().isEmpty()
        ? null
        : table.name() + "." + table.hostFields().get(0)
            + ": @db.compute.host fields cannot be read yet";
  }

  /** The condition of a client, within the rows the rules show. */
  Sql where(Map<String, Object> filter, ReadRules rules) {
    Map<String, Object> scope = rules.scope();
    if (scope != null) {
      gate.values(scope);
    }
    return FilterSql.where(table, filter, rules, scope);
  }

  /** A condition of the application itself, which sees all; null for none. */
  Sql within(Map<String, Object> scope) {
    if (scope == null || scope.isEmpty()) {
      return Sql.ALWAYS;
    }
    gate.values(scope);
    return FilterSql.where(table, scope);
  }

  long count(Sql where) {
    return database.count(
        new Sql("SELECT COUNT(*) as cnt" + from + where.text(), where.params()));
  }

  /** The rows with the columns of {@code shown}. {@code keys} are read too, to join other rows by. */
  Found find(
      List<AtColumn> shown, List<AtColumn> keys, Sql where, String orderBy, Long limit, Long skip) {
    List<AtColumn> columns = with(shown, keys);
    StringBuilder text = select(columns).append(from).append(where.text()).append(orderBy);
    List<Object> params = new ArrayList<>(where.params());
    if (limit != null) {
      text.append(" LIMIT ?");
      params.add(limit);
    }
    if (skip != null) {
      text.append(" OFFSET ?");
      params.add(skip);
    }
    return found(shown, columns, new Sql(text.toString(), params));
  }

  /** As {@link #find}, with the limits for each group of rows that share the values of {@code by}. */
  Found findOfEach(
      List<AtColumn> by, List<AtColumn> shown, List<AtColumn> keys, Sql where, String orderBy,
      Long limit, Long skip) {
    List<AtColumn> columns = with(shown, keys);
    String text =
        "SELECT * FROM (" + select(columns) + ", ROW_NUMBER() OVER (PARTITION BY " + names(by)
            + orderBy + ") AS " + NUMBER + from + where.text() + ") AS \"__atscript_p\" WHERE "
            + NUMBER + " > ?";
    List<Object> params = new ArrayList<>(where.params());
    long after = skip == null ? 0 : skip;
    params.add(after);
    if (limit != null) {
      text += " AND " + NUMBER + " <= ?";
      params.add(after + limit);
    }
    return found(shown, columns, new Sql(text + " ORDER BY " + NUMBER, params));
  }

  private Found found(List<AtColumn> shown, List<AtColumn> columns, Sql sql) {
    List<Object[]> cells = database.select(sql, columns);
    return new Found(
        table,
        columns,
        cells,
        cells.isEmpty() ? List.of() : RowPlan.rows(new RowPlan(table, columns, shown.size()), cells));
  }

  private static List<AtColumn> with(List<AtColumn> shown, List<AtColumn> keys) {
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

  private static StringBuilder select(List<AtColumn> columns) {
    return new StringBuilder("SELECT ").append(names(columns));
  }

  private static String names(List<AtColumn> columns) {
    StringBuilder out = new StringBuilder();
    for (AtColumn column : columns) {
      out.append(out.isEmpty() ? "" : ", ").append(Sql.quote(column.name()));
    }
    return out.toString();
  }
}
