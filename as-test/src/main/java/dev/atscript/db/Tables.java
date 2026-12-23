package dev.atscript.db;

import java.util.List;
import java.util.Map;

/** What the tests do to tables beside the requests of clients: by filter, and with no rules. */
public final class Tables {
  private final Database database;

  public Tables(Database database) {
    this.database = database;
  }

  /** Stores rows as the server itself may: as a client does, with no rules. */
  public Map<String, Object> insert(AtTable table, Object rows) {
    return new TableWriter(table, database).insert(rows, null, ReadRules.ALL, WriteRules.ALL);
  }

  public void insertAll(AtTable table, Object rows) {
    if (rows instanceof List<?> list && !list.isEmpty()) {
      insert(table, list);
    }
  }

  /** Changes the row a patch names. */
  public Map<String, Object> update(AtTable table, Map<String, Object> patch) {
    return new TableWriter(table, database).update(patch, ReadRules.ALL, WriteRules.ALL);
  }

  public long delete(AtTable table, Map<String, Object> filter) {
    return database.update(statement(table, "DELETE FROM " + table.quoted(), filter));
  }

  public long count(AtTable table, Map<String, Object> filter) {
    return database.count(statement(table, "SELECT COUNT(*) FROM " + table.quoted(), filter));
  }

  /** All rows, in the order of the primary key. */
  public List<Map<String, Object>> all(AtTable table) {
    RowSource source = new RowSource(table, database);
    return source
        .find(
            List.copyOf(table.columns().values()), List.of(), Sql.ALWAYS,
            source.sorting.pageOrder(Map.of()), null, null)
        .rows();
  }

  /** All an action has read of a row. */
  public static Map<String, Object> values(ActionRow row) {
    return row.values;
  }

  private static Sql statement(AtTable table, String start, Map<String, Object> filter) {
    if (!filter.isEmpty()) {
      table.gate().values(filter);
    }
    Sql where = FilterSql.where(table, filter);
    return new Sql(start + " WHERE " + where.text(), where.params());
  }

  public <T> T transaction(java.util.function.Supplier<T> work) {
    return database.transaction(work);
  }
}
