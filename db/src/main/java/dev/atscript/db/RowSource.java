package dev.atscript.db;

import dev.atscript.db.GeoSearch.Near;
import dev.atscript.db.TextSearch.Excerpt;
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
    return found(
        shown,
        columns,
        page(columns, where, new Sql(orderBy, List.of()), limit, skip));
  }

  /** As {@link #find}, with an excerpt of a field in each row as {@code $snippet}. */
  Found find(
      List<AtColumn> shown, List<AtColumn> keys, Sql where, Sql orderBy, Long limit, Long skip,
      Excerpt excerpt) {
    List<AtColumn> columns = with(shown, keys);
    if (excerpt == null) {
      return found(shown, columns, page(columns, where, orderBy, limit, skip));
    }
    Sql page = page(with(columns, List.of(excerpt.column())), where, orderBy, limit, skip);
    // (around the page, so that only the rows of the page are gone through; they keep their order)
    StringBuilder text = new StringBuilder("SELECT ");
    columns.forEach(column -> text.append("p.").append(Sql.quote(column.name())).append(", "));
    text.append("ts_headline('").append(excerpt.config()).append("', p.");
    text.append(Sql.quote(excerpt.column().name())).append(", ").append(excerpt.query().text());
    text.append(", ?) AS \"$snippet\" FROM (").append(page.text()).append(") AS p");
    List<Object> params = new ArrayList<>(excerpt.query().params());
    params.add(Snippet.OPTIONS);
    params.addAll(page.params());
    Found found =
        found(shown, columns, new Sql(text.toString(), params), List.of(excerpt.as()));
    for (int i = 0; i < found.rows.size(); i++) {
      Object marked = found.cells.get(i)[columns.size()];
      found.rows.get(i).put("$snippet", Snippet.of(marked, excerpt.size()));
    }
    return found;
  }

  /** The nearest rows, with their distance in meters as {@code $distance}. */
  Found near(
      List<AtColumn> shown, List<AtColumn> keys, Sql where, Near near, long limit, Long skip) {
    List<AtColumn> columns = with(shown, keys);
    Sql page = near.select(names(columns) + ", ", rowsOf(where)).then(Near.order() + " LIMIT ?");
    List<Object> params = new ArrayList<>(page.params());
    params.add(limit);
    if (skip != null) {
      params.add(skip);
    }
    String text = "SELECT *" + page.text() + (skip == null ? "" : " OFFSET ?");
    Found found = found(shown, columns, new Sql(text, params), List.of(Near.COLUMN));
    for (int i = 0; i < found.rows.size(); i++) {
      found.rows.get(i).put("$distance", found.cells.get(i)[columns.size()]);
    }
    return found;
  }

  long count(Sql where, Near near) {
    Sql rows = near.select("", rowsOf(where));
    return database.count(new Sql("SELECT COUNT(*) AS cnt" + rows.text(), rows.params()));
  }

  private Sql rowsOf(Sql where) {
    return new Sql(from + where.text(), where.params());
  }

  /** The rows of a statement of its own, which gives {@code columns}. */
  List<Map<String, Object>> read(List<AtColumn> columns, Sql sql) {
    return found(columns, columns, sql).rows();
  }

  /** The number a statement gives. */
  long number(Sql sql) {
    return database.count(sql);
  }

  private Sql page(List<AtColumn> columns, Sql where, Sql orderBy, Long limit, Long skip) {
    StringBuilder text =
        select(columns).append(from).append(where.text()).append(orderBy.text());
    List<Object> params = new ArrayList<>(where.params());
    params.addAll(orderBy.params());
    if (limit != null) {
      text.append(" LIMIT ?");
      params.add(limit);
    }
    if (skip != null) {
      text.append(" OFFSET ?");
      params.add(skip);
    }
    return new Sql(text.toString(), params);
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
    return found(shown, columns, sql, List.of());
  }

  /** {@code more}: what the statement gives after the columns, for the caller. */
  private Found found(List<AtColumn> shown, List<AtColumn> columns, Sql sql, List<AtColumn> more) {
    List<Object[]> cells = database.select(sql, with(columns, more));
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
