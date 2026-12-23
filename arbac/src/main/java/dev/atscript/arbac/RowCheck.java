package dev.atscript.arbac;

import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Tells whether rows meet a condition without the database, where that is certain: null where it is
 * not.
 */
final class RowCheck implements FilterVisitor<Boolean> {
  private final AtTable table;
  private final Map<String, Object> row;

  private RowCheck(AtTable table, Map<String, Object> row) {
    this.table = table;
    this.row = row;
  }

  /** Whether all rows meet the condition; false as soon as one certainly does not. */
  static Boolean meet(
      AtTable table, List<Map<String, Object>> rows, Map<String, Object> condition) {
    Boolean out = true;
    for (Map<String, Object> row : rows) {
      Boolean one = Filters.walkFilter(condition, new RowCheck(table, row));
      if (Boolean.FALSE.equals(one)) {
        return false;
      }
      out = one == null ? null : out;
    }
    return out;
  }

  @Override
  public Boolean comparison(String field, String op, Object value) {
    AtColumn column = table.columns().get(field);
    // (one the database fills in, or cannot compare)
    if (column == null || column.encrypted() || !given(field)) {
      return null;
    }
    boolean number = column.design().equals("decimal") || column.design().equals("long");
    Object own = number ? number(value(field)) : value(field);
    return compare(own, op, number ? number(value) : value, table.exactTexts(column));
  }

  private static Boolean compare(Object own, String op, Object value, boolean exact) {
    return switch (op) {
      case "$eq" -> same(own, value, exact);
      case "$ne" -> negated(same(own, value, exact));
      case "$in" -> value instanceof List<?> list ? any(own, list, exact) : null;
      case "$nin" -> value instanceof List<?> list ? negated(any(own, list, exact)) : null;
      case "$exists" -> value instanceof Boolean there ? (own != null) == there : null;
      case "$gt", "$gte", "$lt", "$lte" -> ordered(own, op, value);
      default -> null;
    };
  }

  /** A value of a field of numbers that are written as texts too. */
  private static Object number(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(RowCheck::number).toList();
    }
    try {
      return value instanceof String text ? new BigDecimal(text) : value;
    } catch (NumberFormatException e) {
      return value;
    }
  }

  private boolean given(String path) {
    Object at = row;
    for (String name : path.split("\\.")) {
      if (!(at instanceof Map<?, ?> map) || !map.containsKey(name)) {
        return false;
      }
      at = map.get(name);
    }
    return true;
  }

  private Object value(String path) {
    Object at = row;
    for (String name : path.split("\\.")) {
      at = ((Map<?, ?>) at).get(name);
    }
    return at;
  }

  private static Boolean any(Object own, List<?> values, boolean exact) {
    Boolean out = false;
    for (Object value : values) {
      Boolean one = value == null && own == null ? null : same(own, value, exact);
      if (Boolean.TRUE.equals(one)) {
        return true;
      }
      out = one == null ? null : out;
    }
    return out;
  }

  private static Boolean same(Object a, Object b, boolean exact) {
    if (a == null || b == null) {
      return a == b;
    }
    if (a instanceof Number x && b instanceof Number y) {
      return decimal(x).compareTo(decimal(y)) == 0;
    }
    if (a instanceof String x && b instanceof String y) {
      // (some databases take texts for the same that differ in case, accents or spaces at the end)
      return x.equals(y)
          ? Boolean.TRUE
          : exact || plain(x) && plain(y) && !x.equalsIgnoreCase(y) ? Boolean.FALSE : null;
    }
    return a instanceof Boolean && b instanceof Boolean ? (Boolean) a.equals(b) : null;
  }

  private static boolean plain(String text) {
    return text.equals(text.strip()) && text.chars().allMatch(c -> c < 128);
  }

  /** (texts have an order that is the database's own) */
  private static Boolean ordered(Object own, String op, Object value) {
    if (own == null) {
      return false;
    }
    if (!(own instanceof Number a) || !(value instanceof Number b)) {
      return null;
    }
    int order = decimal(a).compareTo(decimal(b));
    return switch (op) {
      case "$gt" -> order > 0;
      case "$gte" -> order >= 0;
      case "$lt" -> order < 0;
      default -> order <= 0;
    };
  }

  private static BigDecimal decimal(Number n) {
    return new BigDecimal(n.toString());
  }

  // ── Of three values: true, false, not known ───────────────────────────────

  @Override
  public Boolean and(List<Boolean> children) {
    return children.contains(false) ? Boolean.FALSE : children.contains(null) ? null : true;
  }

  @Override
  public Boolean or(List<Boolean> children) {
    return children.contains(true) ? Boolean.TRUE : children.contains(null) ? null : false;
  }

  @Override
  public Boolean not(Boolean child) {
    return negated(child);
  }

  private static Boolean negated(Boolean child) {
    return child == null ? null : !child;
  }

  @Override
  public Boolean relation(String field, String op, Map<String, Object> operand) {
    return null;
  }
}
