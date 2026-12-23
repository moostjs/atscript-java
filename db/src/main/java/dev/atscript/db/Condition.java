package dev.atscript.db;

/** Which rows of a table. The {@link RowSource} of the table makes it, and only that one reads it. */
interface Condition {
  /** All rows, of any table. */
  Condition ALL = Sql.ALWAYS;

  /** Both conditions, or the one there is. */
  Condition and(Condition other);
}
