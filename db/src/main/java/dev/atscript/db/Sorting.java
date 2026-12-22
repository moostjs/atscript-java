package dev.atscript.db;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The ORDER BY of a checked {@code $sort}. */
final class Sorting {
  private final AtTable table;
  private final List<List<String>> total;

  Sorting(AtTable table) {
    this.table = table;
    this.total = table.unique();
  }

  /** {@code " ORDER BY …"}, or an empty text when no order is asked for. */
  String orderBy(Map<String, Object> controls) {
    if (!(controls.get("$sort") instanceof Map<?, ?> given) || given.isEmpty()) {
      return "";
    }
    Map<AtColumn, Boolean> descending = new LinkedHashMap<>();
    boolean last = false;
    for (Map.Entry<?, ?> entry : given.entrySet()) {
      last = ((Number) entry.getValue()).intValue() < 0;
      descending.put(table.columns().get((String) entry.getKey()), last);
    }
    // Rows equal in every key would come in any order, and pages would overlap: the primary key
    // decides, in the direction one index can serve.
    if (!isTotal(descending.keySet())) {
      for (String path : table.primaryKey()) {
        descending.putIfAbsent(table.columns().get(path), last);
      }
    }
    Map<?, ?> nulls = controls.get("$nulls") instanceof Map<?, ?> asked ? asked : Map.of();
    return " ORDER BY "
        + descending.entrySet().stream()
            .map(key -> order(key.getKey(), key.getValue(), nulls.get(key.getKey().path())))
            .collect(Collectors.joining(", "));
  }

  /** As {@link #orderBy}; by the primary key when no order is asked for. */
  String pageOrder(Map<String, Object> controls) {
    if (controls.get("$sort") instanceof Map<?, ?> given && !given.isEmpty()
        || table.primaryKey().isEmpty()) {
      return orderBy(controls);
    }
    return " ORDER BY "
        + table.primaryKey().stream()
            .map(path -> order(table.columns().get(path), false, null))
            .collect(Collectors.joining(", "));
  }

  private boolean isTotal(Collection<AtColumn> columns) {
    Set<String> names = columns.stream().map(AtColumn::name).collect(Collectors.toSet());
    return total.stream().anyMatch(names::containsAll);
  }

  /** Whether a row may have no value to order it by. */
  static boolean nullable(AtTable table, AtColumn column) {
    return table.view() || column.optional() || column.partial() || column.derived();
  }

  private String order(AtColumn column, boolean descending, Object asked) {
    String key = Sql.quote(column.name()) + (descending ? " DESC" : " ASC");
    Object nulls = asked == null ? column.type().meta("db.sort.nulls") : asked;
    if (nulls == null || !nullable(table, column)) {
      return key;
    }
    // (PostgreSQL puts NULL after every value; naming its own order would keep an index unused)
    boolean first = nulls.equals("first");
    return first == descending ? key : key + (first ? " NULLS FIRST" : " NULLS LAST");
  }
}
