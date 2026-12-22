package dev.atscript.db;

import java.util.List;

/** Runs the statements of a table. */
public interface Database {
  /** The rows of a SELECT: a cell for each of {@code columns}, null for NULL. */
  List<Object[]> select(Sql sql, List<AtColumn> columns);

  /** The number a {@code SELECT COUNT(*)} gives. */
  long count(Sql sql);
}
