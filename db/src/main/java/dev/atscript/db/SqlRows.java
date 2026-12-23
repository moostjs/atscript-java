package dev.atscript.db;

import dev.atscript.db.FilterSql.Operand;
import dev.atscript.db.SearchIndex.SqlMatch;
import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.db.TextSearch.Search;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** Reads rows of one table with SQL. */
final class SqlRows extends RowSource {
  /** Numbers the related rows of each row; not shown. */
  private static final String NUMBER = Sql.quote("__atscript_rn");

  /**
   * Rows of the table, in an order.
   *
   * @param joined what stands beside the table in the statement, {@link Sql#NOTHING} for nothing
   */
  record Rows(Sql joined, Sql where, Sql order) {
    /** The same rows, those of another condition only. */
    Rows of(Sql scope) {
      return new Rows(joined, scope.and(where), order);
    }
  }

  private final Database database;
  private final String from;

  SqlRows(AtTable table, Database database) {
    super(table);
    this.database = database;
    this.from = " FROM " + table.quoted() + " WHERE ";
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  @Override
  Sql where(Map<String, Object> filter, ReadRules rules, Map<String, Object> scope) {
    return FilterSql.where(table, filter, rules, scope);
  }

  @Override
  Sql found(Search search, Condition where) {
    Sql rows = (Sql) where;
    return search.match() == null ? rows : rows.and(match(search).condition());
  }

  private static SqlMatch match(Search search) {
    return (SqlMatch) search.match();
  }

  @Override
  Sql matching(List<AtColumn> columns, List<List<Object>> keys) {
    return FilterSql.matching(table.dialect(), columns, keys);
  }

  private String orderBy(List<Key> order) {
    return orderBy(table, order);
  }

  static String orderBy(AtTable table, List<Key> order) {
    return order.isEmpty()
        ? ""
        : " ORDER BY "
            + order.stream().map(key -> order(table, key)).collect(Collectors.joining(", "));
  }

  private static String order(AtTable table, Key key) {
    String name = Sql.quote(key.column().name());
    return key.nullsFirst() == null
        ? name + (key.descending() ? " DESC" : " ASC")
        : table.dialect().order(name, key.descending(), key.nullsFirst());
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  @Override
  long count(Condition condition) {
    Sql where = (Sql) condition;
    return database.count(
        new Sql("SELECT COUNT(*) as cnt" + from + where.text(), where.params()));
  }

  @Override
  Found find(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, List<Key> order, Long limit,
      Long skip) {
    List<AtColumn> columns = with(shown, keys);
    return found(shown, columns, page(names(columns), rows((Sql) where, order), limit, skip));
  }

  private Rows rows(Sql where, List<Key> order) {
    return new Rows(Sql.NOTHING, where, new Sql(orderBy(order), List.of()));
  }

  @Override
  Found find(List<AtColumn> shown, List<AtColumn> keys, Page asked, Long limit, Long skip) {
    Rows rows =
        asked.best()
            ? match(asked.search()).best().of((Sql) asked.where())
            : rows(found(asked.search(), asked.where()), asked.order());
    Excerpt excerpt = asked.excerpt();
    List<AtColumn> columns = with(shown, keys);
    if (excerpt == null) {
      return found(shown, columns, page(names(columns), rows, limit, skip));
    }
    SearchIndex index = excerpt.index();
    Sql page = page(index.withSource(columns, excerpt.column()), rows, limit, skip);
    Found found =
        found(shown, columns, index.excerpts(columns, page, excerpt), List.of(excerpt.as()));
    for (int i = 0; i < found.rows().size(); i++) {
      Object marked = found.cells().get(i)[columns.size()];
      found.rows().get(i).put("$snippet", index.told(marked, excerpt.size()));
    }
    return found;
  }

  @Override
  Found near(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, Ranking near, List<Key> order,
      long limit, Long skip) {
    List<AtColumn> columns = with(shown, with(keys, near.ties()));
    StringBuilder nearest = new StringBuilder(Ranking.ORDER);
    near.ties().forEach(tie -> nearest.append(", ").append(Sql.quote(tie.name())).append(" ASC"));
    Sql page = near.select(names(columns) + ", ", rowsOf((Sql) where)).then(nearest + " LIMIT ?");
    List<Object> params = new ArrayList<>(page.params());
    params.add(limit);
    if (skip != null) {
      params.add(skip);
    }
    String text = "SELECT *" + page.text() + (skip == null ? "" : " OFFSET ?");
    Found found = found(shown, columns, new Sql(text, params), List.of(Ranking.COLUMN));
    for (int i = 0; i < found.rows().size(); i++) {
      near.tell(found.rows().get(i), found.cells().get(i)[columns.size()]);
    }
    return found;
  }

  @Override
  long count(Condition where, Ranking near, long reach) {
    Sql rows = near.select("", rowsOf((Sql) where));
    return database.count(new Sql("SELECT COUNT(*) AS cnt" + rows.text(), rows.params()));
  }

  private Sql rowsOf(Sql where) {
    return new Sql(from + where.text(), where.params());
  }

  private Sql page(String names, Rows rows, Long limit, Long skip) {
    StringBuilder text =
        new StringBuilder("SELECT ").append(names).append(" FROM ").append(table.quoted());
    text.append(rows.joined.text()).append(" WHERE ").append(rows.where.text());
    text.append(rows.order.text());
    List<Object> params = new ArrayList<>(rows.joined.params());
    params.addAll(rows.where.params());
    params.addAll(rows.order.params());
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

  @Override
  Found findOfEach(
      List<AtColumn> by, List<AtColumn> shown, List<AtColumn> keys, Condition condition,
      List<Key> order, Long limit, Long skip) {
    Sql where = (Sql) condition;
    List<AtColumn> columns = with(shown, keys);
    String text =
        "SELECT * FROM (" + select(columns) + ", ROW_NUMBER() OVER (PARTITION BY " + names(by)
            + orderBy(order) + ") AS " + NUMBER + from + where.text() + ") AS \"__atscript_p\" WHERE "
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
    List<AtColumn> all = with(columns, more);
    List<Object[]> cells = database.select(sql, all);
    if (table.sealed()) {
      database.cipher().open(table, all, cells);
    }
    return new Found(
        table,
        columns,
        cells,
        cells.isEmpty() ? List.of() : RowPlan.rows(new RowPlan(table, columns, shown.size()), cells),
        places -> RowPlan.rows(new RowPlan(table, columns, places), cells));
  }

  private static StringBuilder select(List<AtColumn> columns) {
    return new StringBuilder("SELECT ").append(names(columns));
  }

  private static String names(List<AtColumn> columns) {
    return RowSql.names(columns);
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  @Override
  void checkZone(String zone) {
    table.dialect().checkZone(database, zone);
  }

  @Override
  List<Map<String, Object>> totals(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count) {
    TotalsSql sql =
        new TotalsSql(
            table.dialect(),
            level,
            new Sql(table.quoted(), List.of()),
            (Sql) where,
            filter -> FilterSql.condition(table, filter));
    if (outer != null) {
      Sql rows = sql.rows();
      sql =
          new TotalsSql(
              table.dialect(),
              outer,
              new Sql("(" + rows.text() + ") AS \"__as_inner\"", rows.params()),
              Sql.ALWAYS,
              filter ->
                  FilterSql.condition(
                      table.dialect(),
                      filter,
                      name -> {
                        AtColumn column = level.result(name).column();
                        return new Operand(column, Sql.quote(column.name()));
                      }));
    }
    if (count) {
      Sql groups = sql.count();
      return List.of(Map.of("count", groups == null ? 1L : database.count(groups)));
    }
    List<AtColumn> columns = (outer == null ? level : outer).columns();
    return found(columns, columns, sql.rows()).rows();
  }
}
