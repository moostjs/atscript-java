package dev.atscript.db;

import java.util.List;
import java.util.Map;

/** An order of rows by a distance the database computes, the nearest first. */
interface Ranking {
  /** The name of the distance in statements. */
  String DISTANCE = Sql.quote("__atscript_distance");

  String ORDER = " ORDER BY " + DISTANCE + " ASC";

  /** The distance as a column of the answer. */
  AtColumn COLUMN =
      AtColumn.computed(
          "__atscript_distance",
          "__atscript_distance",
          "number",
          ValueKinds.computed("number"),
          "",
          false);

  /**
   * {@code columns} of the rows that are near enough, with their distance: a statement without its
   * SELECT.
   *
   * @param from the rows to look at: {@code FROM … WHERE …}
   */
  Sql select(String columns, Sql from);

  /** What orders rows that are equally near. */
  default List<AtColumn> ties() {
    return List.of();
  }

  /** Tells a client how near its row is. */
  void tell(Map<String, Object> row, Object distance);
}
