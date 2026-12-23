package dev.atscript.arbac;

import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Puts the conditions on rows of several roles together. Null is no condition: all rows. */
final class Conditions {
  /** No row at all. */
  static final Map<String, Object> NOTHING = Map.of("$or", List.of());

  private Conditions() {}

  static Map<String, Object> orNull(Map<String, Object> condition) {
    return condition == null || condition.isEmpty() ? null : condition;
  }

  /** Whether a condition names one of these fields, or one inside. */
  static boolean names(Map<String, Object> condition, Set<String> fields) {
    return condition != null
        && Boolean.TRUE.equals(
            Filters.walkFilter(
                condition,
                new FilterVisitor<Boolean>() {
                  @Override
                  public Boolean comparison(String field, String op, Object value) {
                    return Projection.covers(fields, field);
                  }

                  @Override
                  public Boolean relation(String field, String op, Map<String, Object> operand) {
                    return Projection.covers(fields, field);
                  }

                  @Override
                  public Boolean and(List<Boolean> children) {
                    return children.contains(true);
                  }

                  @Override
                  public Boolean or(List<Boolean> children) {
                    return children.contains(true);
                  }

                  @Override
                  public Boolean not(Boolean child) {
                    return child;
                  }
                }));
  }

  /** The rows any of them admits. */
  static Map<String, Object> either(List<Map<String, Object>> all) {
    if (all.isEmpty() || all.stream().anyMatch(one -> orNull(one) == null)) {
      return null;
    }
    if (all.size() == 1) {
      return all.get(0);
    }
    String field = field(all.get(0));
    if (field != null && all.stream().allMatch(one -> field.equals(field(one)))) {
      List<Object> values = new ArrayList<>();
      all.forEach(one -> values.add(one.get(field)));
      return Map.of(field, Map.of("$in", values));
    }
    return Map.of("$or", List.copyOf(all));
  }

  /** The one field a condition compares with a value, or null for another condition. */
  private static String field(Map<String, Object> condition) {
    if (condition.size() != 1) {
      return null;
    }
    Map.Entry<String, Object> only = condition.entrySet().iterator().next();
    return only.getValue() instanceof Map || only.getValue() instanceof List ? null : only.getKey();
  }

  /** The rows both admit. */
  static Map<String, Object> both(Map<String, Object> a, Map<String, Object> b) {
    if (orNull(a) == null) {
      return orNull(b);
    }
    return orNull(b) == null ? a : Map.of("$and", List.of(a, b));
  }

  /**
   * The rows both let someone reach, and those both let them store.
   *
   * @param check null where it is the filter
   */
  record Rows(Map<String, Object> filter, Map<String, Object> check) {
    Rows and(Rows other) {
      Map<String, Object> filter = both(this.filter, other.filter);
      if (check == null && other.check == null) {
        return new Rows(filter, null);
      }
      Map<String, Object> check =
          both(
              this.check == null ? this.filter : this.check,
              other.check == null ? other.filter : other.check);
      return new Rows(
          filter, Objects.equals(check, filter) ? null : check == null ? Map.of() : check);
    }
  }
}
