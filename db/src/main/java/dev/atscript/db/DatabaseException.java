package dev.atscript.db;

import java.sql.SQLException;

/** The database failed to answer, through no fault of the request. */
public final class DatabaseException extends RuntimeException {
  private static final long serialVersionUID = 1;

  DatabaseException(Sql sql, SQLException cause) {
    super(cause.getMessage() + " in " + sql.text(), cause);
  }
}
