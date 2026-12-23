package dev.atscript.db;

import java.util.List;
import java.util.Map;

/**
 * What the ids of a request are for.
 *
 * @param action the name of the action, for {@link Purpose#ACTION}, else null
 * @param level whether that is for one row or several, else null
 * @param scope the condition the rows this request sees meet ({@link ReadRules#scope()}), or null
 */
public record RowIdUse(
    Purpose purpose, String action, TableAction.Level level, Map<String, Object> scope) {
  /** What is done with the rows. */
  public enum Purpose {
    /** Reading one, with {@code GET /one}. */
    ONE,
    /** Telling which actions one can have, with {@code GET /meta/actions}. */
    AVAILABLE,
    /** Removing one. */
    REMOVE,
    /** Running an action on them. */
    ACTION
  }

  /** A filter for the rows that meet {@code filter} and are there for this request. */
  public Map<String, Object> within(Map<String, Object> filter) {
    return scope == null ? filter : Map.of("$and", List.of(filter, scope));
  }
}
