package dev.atscript.db;

import java.util.List;
import java.util.Map;
import java.util.Set;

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

  /** Sees what a write is about to do, inside its transaction. */
  @FunctionalInterface
  interface Guard {
    void check(Writing writing);
  }

  /** The rows a write is about to store. They are valid. */
  interface Writing {
    WriteAction action();

    /** The rows as they are to be stored, or the changes of rows. Not to be changed. */
    List<Map<String, Object>> rows();

    /** Whether rows that conflict with stored ones are left out instead of refused. */
    boolean ignoresConflicts();

    /** Whether all that is written is taken back when a check refuses it afterwards. */
    boolean undone();

    /** How many different rows there are to change, whether they exist or not. None for an insert. */
    int targets();

    /** How many of these rows are there, and meet a condition. */
    long matching(Map<String, Object> condition);

    /** What the rows refer to by the fields that are written, for each foreign key. */
    List<Referred> referred();
  }

  /** Rows of another table that written rows refer to by a foreign key. */
  interface Referred {
    /** The fields of the written rows. */
    List<String> fields();

    /** The table referred to, or null if the models do not have it. */
    AtTable table();

    /** How many different rows are referred to. */
    int count();

    /** How many of them are there, and meet a condition. */
    long matching(Map<String, Object> condition);

    /** Without what a changed or replaced row refers to already, as it is stored. */
    Referred changed();
  }

  /**
   * Whether clients may send fields that {@link ReadRules} hide from them, such as a password that is
   * set and never shown. By default a hidden field is refused as one there is not.
   */
  default boolean takesHidden() {
    return false;
  }

  /**
   * Whether the client may read the field at {@code path} ({@code lines.qty} for one of related
   * rows): by default what {@code reads}, the rules of the request, say is visible. Asked for a field
   * with a limit, such as {@code @expect.max}, that a patch changes by {@code $inc}, {@code $dec} or
   * {@code $mul}: whether that is refused would tell the stored number step by step, so for a field
   * that cannot be read it always is.
   */
  default boolean reads(String path, ReadRules reads) {
    return reads.visible(path);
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
   * The fields a replace leaves as they are stored, because clients may not write them: {@code
   * "salary"}, or {@code "address.zip"} for one inside an object. What {@link #incoming} still returns
   * of one is stored; if it returns nothing the field may be missing, also a required one. An object
   * that is missing altogether stays as it is if one of its fields does.
   *
   * <p>Called once for all rows of a request, after {@link #incoming}.
   */
  default Set<String> kept() {
    return Set.of();
  }

  /**
   * Looks at what an insert, a replace or an update is about to store, or null for not doing so. For
   * what must be refused before the database says anything about the rows: that there is one with this
   * key already, say.
   */
  default Guard guard() {
    return null;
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
   *
   * <p>It comes after everything the write itself is refused for: a {@code $inc} that would leave the
   * limits of a field has been answered by then. Whether a row may be changed at all belongs into the
   * scope of {@link ReadRules}, or into {@link #guard}.
   */
  default Check check() {
    return null;
  }
}
