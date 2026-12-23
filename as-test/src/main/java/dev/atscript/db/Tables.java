package dev.atscript.db;

import java.util.LinkedHashMap;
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

  /** Stores the rows that are not there yet. */
  public Map<String, Object> insertNew(AtTable table, Object rows) {
    return new TableWriter(table, database)
        .insert(rows, "$onConflict=ignore", ReadRules.ALL, WriteRules.ALL);
  }

  public long delete(AtTable table, Map<String, Object> filter) {
    return database.update(statement(table, "DELETE FROM " + table.quoted(), filter));
  }

  public long count(AtTable table, Map<String, Object> filter) {
    return database.count(statement(table, "SELECT COUNT(*) FROM " + table.quoted(), filter));
  }

  /**
   * What a client gets for a filter and controls, given as they are and not as a query string. (Only
   * so can there be totals of all rows.)
   */
  public Object query(AtTable table, Map<String, Object> filter, Map<String, Object> controls) {
    Map<String, Object> parsed = new LinkedHashMap<>();
    parsed.put("filter", filter);
    parsed.put("controls", new LinkedHashMap<>(controls));
    parsed.put("insights", Map.of());
    TableReader reader = new TableReader(table, database, List.of(), () -> null, (rows, fields) -> {}, null);
    return reader.query(parsed, ReadRules.ALL, ActionRules.ALL);
  }

  /** All rows, in the order of the primary key. */
  public List<Map<String, Object>> all(AtTable table) {
    return find(table, Map.of(), Map.of());
  }

  /** The rows that match. No rule restricts what the filter may name. */
  public List<Map<String, Object>> find(
      AtTable table, Map<String, Object> filter, Map<String, Object> sort) {
    Sql where = filter.isEmpty() ? Sql.ALWAYS : FilterSql.where(table, filter);
    RowSource source = new RowSource(table, database);
    return source
        .find(
            List.copyOf(table.columns().values()), List.of(), where,
            source.sorting.pageOrder(sort), null, null)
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
