package dev.atscript.db;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** The order a checked {@code $sort} asks for. */
final class Sorting {
  /**
   * A column rows are ordered by.
   *
   * @param nullsFirst null where the database may decide
   */
  record Key(AtColumn column, boolean descending, Boolean nullsFirst) {}

  private final AtTable table;
  private final List<List<String>> total;

  Sorting(AtTable table) {
    this.table = table;
    this.total = table.unique();
  }

  /** Empty when no order is asked for. */
  List<Key> orderBy(Map<String, Object> controls) {
    if (!(controls.get("$sort") instanceof Map<?, ?> given) || given.isEmpty()) {
      return List.of();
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
    return descending.entrySet().stream()
        .map(key -> order(key.getKey(), key.getValue(), nulls.get(key.getKey().path())))
        .toList();
  }

  /** As {@link #orderBy}; by the primary key when no order is asked for. */
  List<Key> pageOrder(Map<String, Object> controls) {
    if (controls.get("$sort") instanceof Map<?, ?> given && !given.isEmpty()
        || table.primaryKey().isEmpty()) {
      return orderBy(controls);
    }
    return table.primaryKey().stream()
        .map(path -> order(table.columns().get(path), false, null))
        .toList();
  }

  private boolean isTotal(Collection<AtColumn> columns) {
    Set<String> names = columns.stream().map(AtColumn::name).collect(Collectors.toSet());
    return total.stream().anyMatch(names::containsAll);
  }

  /** Whether a row may have no value to order it by. */
  static boolean nullable(AtTable table, AtColumn column) {
    return table.view() || column.optional() || column.partial() || column.derived()
        || table.dialect().documents() && inOptional(table, column.path());
  }

  /** Whether an object around a field may be missing, and the field with it. */
  private static boolean inOptional(AtTable table, String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      String around = path.substring(0, dot);
      AtColumn column = table.columns().get(around);
      if (column == null
          ? table.objects().get(around) != AtTable.Empty.REQUIRED
          : column.optional()) {
        return true;
      }
    }
    return false;
  }

  private Key order(AtColumn column, boolean descending, Object asked) {
    Object nulls = asked == null ? column.type().meta("db.sort.nulls") : asked;
    return new Key(
        column,
        descending,
        nulls == null || !nullable(table, column) ? null : nulls.equals("first"));
  }
}
