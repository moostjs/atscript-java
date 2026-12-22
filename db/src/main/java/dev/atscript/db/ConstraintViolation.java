package dev.atscript.db;

import java.util.List;

/**
 * A write the database refused because of a key. The table turns it into the answer that names the
 * fields.
 */
public final class ConstraintViolation extends RuntimeException {
  private static final long serialVersionUID = 1;

  /** The rule that was broken. */
  public enum Kind {
    /** Another row has the key already. */
    UNIQUE,
    /** The row refers to one that does not exist. */
    MISSING_TARGET,
    /** Rows of another table refer to the row. */
    STILL_REFERENCED
  }

  private final Kind kind;
  private final String name;
  private final transient List<String> columns;
  private final String referencedBy;

  /**
   * @param name the constraint or index, or null
   * @param columns the columns of the key, empty when the database does not say
   * @param referencedBy the table with the referring rows, or null
   */
  public ConstraintViolation(
      Kind kind, String name, List<String> columns, String referencedBy, Throwable cause) {
    super(cause == null ? kind.toString() : cause.getMessage(), cause);
    this.kind = kind;
    this.name = name;
    this.columns = List.copyOf(columns);
    this.referencedBy = referencedBy;
  }

  public Kind kind() {
    return kind;
  }

  public String name() {
    return name;
  }

  public List<String> columns() {
    return columns;
  }

  public String referencedBy() {
    return referencedBy;
  }
}
