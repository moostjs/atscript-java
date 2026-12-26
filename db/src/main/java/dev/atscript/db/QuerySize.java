package dev.atscript.db;

import java.util.Map;

/**
 * Refuses a query with more conditions than are worth checking, for which one request would keep the
 * server busy for seconds, or with more values than every database takes. (Clients meet this only with
 * a query in a body.)
 */
final class QuerySize {
  private static final int MOST_CONDITIONS = 5000;

  /** SQLite binds 32,766 values in a statement. */
  private static final int MOST_VALUES = 30_000;

  private int conditions;
  private int values;

  private QuerySize() {}

  /** {@code parsed} is a query with its {@code filter} and {@code controls}. */
  static void check(Map<String, Object> parsed) {
    QuerySize size = new QuerySize();
    size.count(parsed.get("filter"));
    size.count(parsed.get("controls"));
    if (size.conditions > MOST_CONDITIONS) {
      throw RequestException.invalidQuery(
          "", "A query may have at most " + MOST_CONDITIONS + " conditions");
    }
    if (size.values > MOST_VALUES) {
      throw RequestException.invalidQuery("", "A query may have at most " + MOST_VALUES + " values");
    }
  }

  private void count(Object node) {
    if (node instanceof Iterable<?> list) {
      list.forEach(this::count);
    } else if (node instanceof Map<?, ?> map) {
      map.forEach(
          (key, value) -> {
            if (!((String) key).startsWith("$")) {
              conditions++;
            }
            count(value);
          });
    } else {
      values++;
    }
  }
}
