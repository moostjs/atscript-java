package dev.atscript.db;

import java.util.Map;

/**
 * What one request may see of a table; what it may not see, it cannot write either. The defaults
 * allow everything. A controller implements it from the signed-in user.
 */
public interface ReadRules {
  /** No restrictions. */
  ReadRules ALL = new ReadRules() {};

  /**
   * Whether the field at {@code path} ({@code address.city}) exists for this request. A hidden field
   * is left out of the rows, and a query or a write naming it is answered as if there were no such
   * field. Asked for objects around fields too, for relations ({@code team}), and for the fields of
   * related rows ({@code team.name}).
   */
  default boolean visible(String path) {
    return true;
  }

  /**
   * Whether related rows have a visible field at {@code path} also where the request does not say which
   * ones it wants. One that is only there for those who name it is not.
   */
  default boolean given(String path) {
    return true;
  }

  /** Whether the rules name the fields there are, rather than those there are not. */
  default boolean namesFields() {
    return false;
  }

  /**
   * The condition rows must meet beside the client's own filter ({@code {"teamId": 7}}), or null for
   * none. It applies to reads by id as well: a row outside it does not exist for this request, and
   * is not changed or removed. What rows a request may store is for {@link WriteRules#check}.
   */
  default Map<String, Object> scope() {
    return null;
  }

  /**
   * The condition related rows must meet to exist for this request, or null for none: others are not
   * loaded, filters by related rows do not see them, and a write does not change, remove, link or
   * unlink them. {@code relation} is the path from this table: {@code tasks}, {@code
   * tasks.comments}.
   */
  default Map<String, Object> scope(String relation) {
    return null;
  }

  /**
   * Looks at the controls of a request ({@code $select}, {@code $groupBy}, …) before they are used,
   * and returns a text for the client to refuse it, or null. It may put in another {@code $limit}, or
   * {@code $size} for pages:
   *
   * <pre>{@code
   * if (controls.containsKey("$having")) {
   *   return "$having is not for your role";
   * }
   * controls.merge("$limit", 100L, (asked, most) -> Math.min(((Number) asked).longValue(), 100L));
   * return null;
   * }</pre>
   *
   * <p>They are valid by then, but for the fields they name. For totals of totals it is asked about
   * each level.
   */
  default String controls(QueryKind kind, Map<String, Object> controls) {
    return null;
  }

  /**
   * Called for each relation a query of a client loads the rows of, or filters by, before anything
   * else of the query is looked at. An exception refuses the query. For what is used of the related
   * rows, the rules for these are asked as well.
   *
   * @param relation its path: {@code author}, and {@code author.books} for one used inside of that
   */
  default void uses(String relation) {}

  /** Whether a query may ask for totals of totals ({@code $from}). */
  default boolean nestedTotals() {
    return true;
  }

  /** The rules for the rows a relation leads to. */
  default ReadRules related(String relation) {
    ReadRules outer = this;
    return this == ALL
        ? ALL
        : new ReadRules() {
          @Override
          public boolean visible(String path) {
            return outer.visible(relation + "." + path);
          }

          @Override
          public boolean given(String path) {
            return outer.given(relation + "." + path);
          }

          @Override
          public boolean namesFields() {
            return outer.namesFields();
          }

          @Override
          public Map<String, Object> scope() {
            return outer.scope(relation);
          }

          @Override
          public Map<String, Object> scope(String next) {
            return outer.scope(relation + "." + next);
          }
        };
  }
}
