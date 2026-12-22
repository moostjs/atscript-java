package dev.atscript.query;

import java.util.List;
import java.util.Map;

/**
 * What {@link Filters#walkFilter} calls for each part of a filter.
 *
 * @param <R> the result of a part: SQL text, a boolean, a rewritten filter, …
 */
public interface FilterVisitor<R> {
  /** One comparison. A bare value comes as {@code $eq}. */
  R comparison(String field, String op, Object value);

  R and(List<R> children);

  R or(List<R> children);

  R not(R child);

  /**
   * A relational predicate, {@code $some} or {@code $none}. The operand is a filter on the related
   * entity and is not walked. By default a filter that holds a predicate is refused.
   */
  default R relation(String field, String op, Map<String, Object> operand) {
    throw new IllegalArgumentException(
        "Relational predicate \"" + op + "\" on \"" + field
            + "\" is not supported by this filter visitor");
  }
}
