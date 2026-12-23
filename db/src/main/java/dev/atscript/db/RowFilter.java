package dev.atscript.db;

import dev.atscript.internal.JsRegex;
import dev.atscript.internal.JsValues;
import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import dev.atscript.query.RegExpValue;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A filter for rows that are in no database: plain JSON values by the names of their fields. A field
 * without a value counts as null; a list has a value when one of its items has it.
 */
final class RowFilter implements FilterVisitor<Predicate<Map<String, Object>>> {
  private static final Pattern NUMBER =
      Pattern.compile("[+-]?(?=\\.?\\d)\\d*(?:\\.\\d*)?(?:[eE]([+-]?\\d{1,6}))?");
  private static final int MAX_EXPONENT = 6200;

  private static final Pattern LITERAL = Pattern.compile("/(.+)/([gimsuy]*)");
  private static final Pattern QUANTIFIER =
      Pattern.compile("(?:[*+?]|\\{(\\d+)(,(\\d*))?\\})\\??");

  /** The most times a pattern may repeat a group that itself holds a choice. */
  private static final int MAX_CHOICE_REPEATS = 5;

  /** The fields whose values are numbers kept as text: {@code 1.0} is {@code 1.00}. */
  private final Set<String> exact;

  private RowFilter(Set<String> exact) {
    this.exact = exact;
  }

  /**
   * @param exact the fields whose values are numbers kept as text, compared as numbers
   * @throws RequestException for an operator or a pattern that cannot be used
   */
  static Predicate<Map<String, Object>> of(Map<String, Object> filter, Set<String> exact) {
    Predicate<Map<String, Object>> out = Filters.walkFilter(filter, new RowFilter(exact));
    return out == null ? row -> true : out;
  }

  @Override
  public Predicate<Map<String, Object>> and(List<Predicate<Map<String, Object>>> children) {
    return row -> children.stream().allMatch(child -> child.test(row));
  }

  @Override
  public Predicate<Map<String, Object>> or(List<Predicate<Map<String, Object>>> children) {
    return row -> children.stream().anyMatch(child -> child.test(row));
  }

  @Override
  public Predicate<Map<String, Object>> not(Predicate<Map<String, Object>> child) {
    return child.negate();
  }

  @Override
  public Predicate<Map<String, Object>> relation(
      String field, String op, Map<String, Object> operand) {
    throw RequestException.badRequest(
        field, "\"" + field + "\" has no related rows to filter by", "REL_FILTER_NOT_SUPPORTED", null);
  }

  @Override
  public Predicate<Map<String, Object>> comparison(String field, String op, Object value) {
    Predicate<Object> test = test(field, op, value);
    return row -> test.test(at(row, field));
  }

  /** The value of a field, also of one inside objects; of a list of objects those of all of them. */
  private static Object at(Map<?, ?> row, String field) {
    int dot = field.indexOf('.');
    if (dot < 0 || row.containsKey(field)) {
      return row.get(field);
    }
    Object value = row.get(field.substring(0, dot));
    String rest = field.substring(dot + 1);
    if (value instanceof List<?> list) {
      return list.stream()
          .map(one -> one instanceof Map<?, ?> object ? at(object, rest) : null)
          .toList();
    }
    return value instanceof Map<?, ?> object ? at(object, rest) : null;
  }

  private Predicate<Object> test(String field, String op, Object value) {
    boolean number = exact.contains(field);
    return switch (op) {
      case "$eq" -> equal(field, value, number);
      case "$ne" -> equal(field, value, number).negate();
      case "$in" -> in(value, number);
      case "$nin" -> in(value, number).negate();
      case "$gt", "$gte", "$lt", "$lte" -> {
        if (value == null) {
          yield given -> false;
        }
        BigDecimal bound = number ? exact(value) : null;
        yield some(
            given -> given != null && holds(op, bound == null ? null : exact(given), bound, given, value));
      }
      case "$regex" -> some(matching(field, value));
      case "$exists" -> {
        Predicate<Object> none = equal(field, null, false);
        yield given -> value instanceof Boolean asked && asked != none.test(given);
      }
      case "$size" ->
          given -> given instanceof List<?> list && value instanceof Number n && list.size() == n.doubleValue();
      default -> throw RequestException.invalidQuery(field, "Unsupported filter operator: " + op);
    };
  }

  private static Predicate<Object> some(Predicate<Object> test) {
    return given ->
        given instanceof List<?> list ? list.stream().anyMatch(test) : test.test(given);
  }

  private Predicate<Object> equal(String field, Object value, boolean number) {
    if (value instanceof RegExpValue) {
      return some(matching(field, value));
    }
    return given -> matches(given, value, number);
  }

  private static Predicate<Object> in(Object value, boolean number) {
    return value instanceof List<?> list
        ? given -> list.stream().anyMatch(one -> matches(given, one, number))
        : given -> false;
  }

  private static boolean matches(Object given, Object value, boolean number) {
    return given instanceof List<?> list
        ? list.stream().anyMatch(item -> same(item, value, number))
        : same(given, value, number);
  }

  private static boolean same(Object a, Object b, boolean number) {
    BigDecimal x = number ? exact(a) : null;
    BigDecimal y = number ? exact(b) : null;
    return x != null && y != null ? x.compareTo(y) == 0 : Values.same(a, b);
  }

  private static boolean holds(String op, BigDecimal x, BigDecimal bound, Object given, Object value) {
    int order;
    if (x != null && bound != null) {
      order = x.compareTo(bound);
    } else if (given instanceof String a && value instanceof String b) {
      order = a.compareTo(b);
    } else {
      double a = Numbers.ofJs(given);
      double b = Numbers.ofJs(value);
      if (Double.isNaN(a) || Double.isNaN(b)) {
        return false;
      }
      order = a < b ? -1 : a > b ? 1 : 0;
    }
    return switch (op) {
      case "$gt" -> order > 0;
      case "$gte" -> order >= 0;
      case "$lt" -> order < 0;
      default -> order <= 0;
    };
  }

  /** The number a text or a number is, or null. */
  static BigDecimal exact(Object value) {
    if (value instanceof Number n) {
      return Double.isFinite(n.doubleValue()) ? new BigDecimal(JsValues.number(n.doubleValue())) : null;
    }
    if (!(value instanceof String text)) {
      return null;
    }
    String trimmed = Numbers.trim(text);
    Matcher number = NUMBER.matcher(trimmed);
    return number.matches()
            && (number.group(1) == null || Math.abs(Integer.parseInt(number.group(1))) <= MAX_EXPONENT)
        ? new BigDecimal(trimmed)
        : null;
  }

  // ── Patterns ──────────────────────────────────────────────────────────────

  private static Predicate<Object> matching(String field, Object value) {
    String source = JsValues.string(value);
    String flags = "";
    if (value instanceof RegExpValue given) {
      source = given.source();
      flags = given.flags();
    } else {
      Matcher literal = LITERAL.matcher(source);
      if (literal.matches()) {
        source = literal.group(1);
        flags = literal.group(2);
      }
    }
    // (it runs here, not in a database that stops what takes too long)
    String problem =
        "it repeats, more than " + MAX_CHOICE_REPEATS
            + " times, a group that itself holds a repeat or an alternation";
    if (!repeatsNestedChoice(source)) {
      try {
        JsRegex regex = JsRegex.compile(source, flags.replaceAll("[gy]", ""));
        return given -> given != null && regex.test(JsValues.string(given));
      } catch (IllegalArgumentException e) {
        problem = e.getMessage();
      }
    }
    throw RequestException.invalidQuery(
        field, "Invalid pattern for \"" + field + "\" ($regex): " + problem);
  }

  /**
   * Whether a pattern repeats a group that itself holds a repeat or an alternation: {@code (a+)+}.
   * Then there may be more ways to try than anyone can wait for. Repeats in each other multiply.
   */
  private static boolean repeatsNestedChoice(String pattern) {
    // (of each open group: how many times the most repeated choice in it runs, 0 for none)
    Deque<Double> open = new ArrayDeque<>(List.of(0.0));
    double last = 0;
    Matcher quantifier = QUANTIFIER.matcher(pattern);
    for (int i = 0; i < pattern.length(); ) {
      char c = pattern.charAt(i);
      if (quantifier.region(i, pattern.length()).lookingAt()) {
        String count = quantifier.group(1);
        boolean range = quantifier.group(2) != null;
        String most = range ? quantifier.group(3) : count;
        double times =
            count == null
                ? c == '?' ? 1 : Double.POSITIVE_INFINITY
                : most.isEmpty() || range && Double.parseDouble(most) == 0
                    ? Double.POSITIVE_INFINITY
                    : Double.parseDouble(most);
        double repeats = last == 0 ? 0 : last * times;
        if (repeats > MAX_CHOICE_REPEATS) {
          return true;
        }
        hold(open, Math.max(repeats, count == null || range ? 1 : 0));
        i = quantifier.end();
        continue;
      }
      last = 0;
      switch (c) {
        case '\\' -> i++;
        case '[' -> {
          i++;
          while (i < pattern.length() && pattern.charAt(i) != ']') {
            i += pattern.charAt(i) == '\\' ? 2 : 1;
          }
        }
        case '(' -> {
          open.push(0.0);
          if (pattern.startsWith("?", i + 1)) {
            i++;
          }
        }
        case ')' -> {
          if (open.size() > 1) {
            last = open.pop();
            hold(open, last);
          }
        }
        case '|' -> hold(open, 1);
        default -> {}
      }
      i++;
    }
    return false;
  }

  private static void hold(Deque<Double> open, double repeats) {
    open.push(Math.max(open.pop(), repeats));
  }
}
