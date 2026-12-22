package dev.atscript.db;

import java.util.List;
import java.util.Map;

/**
 * What one request may write to a table. The defaults allow everything. A controller implements it
 * from the signed-in user. Any exception refuses the write; nothing of it is stored.
 */
public interface WriteRules {
  /** No restrictions. */
  WriteRules ALL = new WriteRules() {};

  /** Sees the rows a write has stored, inside its transaction. */
  @FunctionalInterface
  interface Check {
    void check(Written written);
  }

  /** The rows a write has stored. */
  interface Written {
    WriteAction action();

    /** A filter for each row, by its primary key. */
    List<Map<String, Object>> rows();

    /** How many of the rows also meet a condition, as they are now. */
    long matching(Map<String, Object> condition);
  }

  /** Called before anything else of a write, to refuse the action altogether. */
  default void allow(WriteAction action) {}

  /**
   * Called for each row or patch before it is validated, to refuse it or to set fields clients may
   * not. The row may be changed, or another one returned.
   *
   * <p>Where {@code @db.depth.limit} lets clients write related rows inside a row, they are in it
   * here: under the name of the relation, a patch has them below {@code $insert}, {@code $update} and
   * so on. The rules of the related table's own controller are not asked about them.
   */
  default Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
    return row;
  }

  /**
   * Checks what an insert, a replace or an update has stored, or null for no check. It is told of the
   * rows of this table, once their related rows are written too:
   *
   * <pre>{@code
   * return written -> {
   *   if (written.matching(Map.of("teamId", teamId)) != written.rows().size()) {
   *     throw new AccessDeniedException("Not your team's row");
   *   }
   * };
   * }</pre>
   */
  default Check check() {
    return null;
  }
}
