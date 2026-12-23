package dev.atscript.db;

import java.util.Map;

/**
 * Which actions one request may run, and on which rows. The defaults allow everything. A controller
 * implements it from the signed-in user.
 */
public interface ActionRules {
  /** No restrictions. */
  ActionRules ALL = new ActionRules() {};

  /** Whether the action exists for this request: if not, it is not listed, and refused when run. */
  default boolean allows(String action) {
    return true;
  }

  /**
   * The condition rows must meet for this action ({@code {"teamId": 7}}), or null for none. It adds
   * to {@link ReadRules#scope()}: the action is not listed on other rows, and running it on one is
   * answered as if there were no such row.
   */
  default Map<String, Object> scope(String action) {
    return null;
  }

  /**
   * Whether the action sees a field of its rows, beside {@link ReadRules#visible}: one that is hidden
   * is missing in the rows it gets, and in those it may refuse.
   */
  default boolean visible(String action, String path) {
    return true;
  }
}
