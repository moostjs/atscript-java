package dev.atscript.db;

import java.util.Map;

/** Why the rows of a table are inserted and read, and no more; and which writes it refuses. */
enum InsertOnly {
  SERIES(
      "db.mongo.timeseries",
      Map.of(
          Write.UPDATE, "its rows are not updated or replaced",
          Write.IGNORE, "an insert cannot ignore conflicts, as the rows have no unique key",
          Write.READ_BACK, "an inserted row cannot be read back, as it has no key",
          Write.REMOVE, "a row has no id to be deleted by",
          Write.NESTED,
              "its rows and related rows are written on their own, not in one nested write",
          // (so that all databases refuse the same)
          Write.TRANSACTION, "it cannot be written inside a transaction")),
  APPEND(
      "db.table.appendOnly",
      Map.of(
          Write.UPDATE, "its rows are not updated or replaced",
          Write.REMOVE, "its rows are not deleted",
          Write.REMOVE_MANY, "its rows are not deleted",
          Write.NESTED_CHANGE,
              "a nested write may insert its rows, not change or remove them"));

  /** What a write asks. */
  enum Write {
    UPDATE,
    REMOVE,
    REMOVE_MANY,
    IGNORE,
    READ_BACK,
    /** Any part in the write of a related row. */
    NESTED,
    /** Its rows are changed or removed by the write of a related row. */
    NESTED_CHANGE,
    TRANSACTION
  }

  private final String annotation;
  private final Map<Write, String> refused;

  InsertOnly(String annotation, Map<Write, String> refused) {
    this.annotation = annotation;
    this.refused = refused;
  }

  /** Refuses a write the table does not take. {@code path} is the field that asks for it. */
  static void check(AtTable table, Write write, String path) {
    InsertOnly by = table.insertOnlyBy();
    String reason = by == null ? null : by.refused.get(write);
    if (reason != null) {
      throw RequestException.insertOnly(
          "Table \"" + table.name() + "\" is insert-only (@" + by.annotation + "): " + reason, path);
    }
  }
}
