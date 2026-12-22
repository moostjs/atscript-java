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
   * field. Asked for objects around fields too.
   */
  default boolean visible(String path) {
    return true;
  }

  /**
   * The condition rows must meet beside the client's own filter ({@code {"teamId": 7}}), or null for
   * none. It applies to reads by id as well: a row outside it does not exist for this request, and
   * is not changed or removed. What rows a request may store is for {@link WriteRules#check}.
   */
  default Map<String, Object> scope() {
    return null;
  }
}
