package dev.atscript.db;

import java.util.List;
import java.util.function.Supplier;

/** Runs the statements of a table. */
public interface Database {
  /**
   * The rows of a SELECT, or of a write with RETURNING: a cell for each of {@code columns}, null for
   * NULL.
   *
   * @throws ConstraintViolation when a write breaks a key
   */
  List<Object[]> select(Sql sql, List<AtColumn> columns);

  /** The number a {@code SELECT COUNT(*)} gives. */
  long count(Sql sql);

  /**
   * Runs a write and tells how many rows it changed.
   *
   * @throws ConstraintViolation when it breaks a key
   */
  long update(Sql sql);

  /**
   * Inserts rows and gives the numbers the database made for their keys, in the order of the rows.
   * Asked only of databases whose writes give no columns back.
   *
   * @throws ConstraintViolation when it breaks a key
   */
  default List<Object> insert(Sql sql) {
    throw new UnsupportedOperationException("A write gives its columns back here");
  }

  /**
   * Runs {@code work} in one transaction, taken back when it throws. Inside another one it is part of
   * that one.
   */
  <T> T transaction(Supplier<T> work);

  /** Whether the caller is in a transaction, so that what it writes may still be taken back. */
  default boolean inTransaction() {
    return false;
  }

  /** Whether {@link #transaction} can take work back: a MongoDB server that stands alone cannot. */
  default boolean undoes() {
    return true;
  }

  /** What seals the values of {@code @db.encrypted} fields, or null: then no table may have any. */
  default FieldCipher cipher() {
    return null;
  }

  /** The database's name for the type a column really has, such as {@code jsonb}. */
  String columnType(AtTable table, AtColumn column);
}
