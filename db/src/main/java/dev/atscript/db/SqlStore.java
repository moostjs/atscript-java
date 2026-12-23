package dev.atscript.db;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Stores rows with SQL. */
final class SqlStore extends RowStore {
  private final Database database;
  private final RowSql sql;

  SqlStore(AtTable table, Database database) {
    super(table);
    this.database = database;
    this.sql = new RowSql(table, database);
  }

  // ── Inserts ───────────────────────────────────────────────────────────────

  @Override
  List<Object> insert(List<Map<String, Object>> rows, boolean ignore) {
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
      if (keys.isEmpty()) {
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

  @Override
  Change replace(Map<String, Object> row, Set<String> left) {
    return sql.replace(sql.cells(row), left);
  }

  @Override
  Change patch(RowPatch patch, Map<String, List<Object>> arrays) {
    return sql.patch(patch, arrays);
  }

  @Override
  Applied apply(
      Change change, Map<String, Object> filter, AtColumn version, Object expected,
      boolean returnKeys) {
    RowSql.Update update = (RowSql.Update) change;
    if (returnKeys && table.dialect().returnsRows()) {
      Sql text = update.where(filter, version, expected, true);
      List<Object[]> changed = sql.writing(update.written(), () -> database.select(text, keys));
      return new Applied(
          changed.size(), changed.size(), changed.stream().map(this::filter).toList());
    }
    List<Map<String, Object>> found =
        returnKeys ? find(keys, filter, true, true).stream().map(this::filter).toList() : List.of();
    Sql text = update.where(found.isEmpty() ? filter : found.get(0), version, expected, false);
    long changed = sql.writing(update.written(), () -> database.update(text));
    return new Applied(changed, changed, changed > 0 ? found : List.of());
  }

  @Override
  Applied applyAll(Change change, Map<String, Object> filter) {
    RowSql.Update update = (RowSql.Update) change;
    Sql text = update.whereAll(filter);
    long changed = sql.writing(update.written(), () -> database.update(text));
    return new Applied(changed, changed, List.of());
  }

  @Override
  List<Object[]> pick(Map<String, Object> filter, List<Sorting.Key> order, Long limit) {
    String after =
        SqlRows.orderBy(table, order)
            + (limit == null ? "" : " LIMIT " + limit)
            + table.dialect().locked();
    return database.select(sql.select(keys, filter, after), keys);
  }

  @Override
  long remove(Map<String, Object> filter) {
    return database.update(sql.delete(filter));
  }

  @Override
  long removeAll(Map<String, Object> filter) {
    return database.update(sql.deleteAll(filter));
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  @Override
  long count(Map<String, Object> filter) {
    return database.count(sql.count(filter));
  }

  @Override
  Object value(AtColumn column, Object cell) {
    return RowPlan.value(column, cell);
  }

  @Override
  List<Object[]> find(
      List<AtColumn> columns, Map<String, Object> filter, boolean one, boolean locked) {
    String after = (one ? " LIMIT 1" : "") + (locked ? table.dialect().locked() : "");
    return database.select(sql.select(columns, filter, after), columns);
  }
}
