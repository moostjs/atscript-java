package dev.atscript.db;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/** The writers of a table and of those its relations lead to, made when they are asked for. */
final class RowWriters {
  final Database database;
  final Clock clock;
  final Supplier<String> uuids;

  /** Whether they write for the application itself, not for a client. */
  final boolean own;

  private final Map<AtTable, RowWriter> known = new ConcurrentHashMap<>();

  RowWriters(Database database, Clock clock, Supplier<String> uuids) {
    this(database, clock, uuids, false);
  }

  RowWriters(Database database, Clock clock, Supplier<String> uuids, boolean own) {
    this.database = database;
    this.clock = clock;
    this.uuids = uuids;
    this.own = own;
  }

  RowWriter of(AtTable table) {
    RowWriter writer = known.get(table);
    return writer == null
        ? known.computeIfAbsent(table, missing -> new RowWriter(missing, this))
        : writer;
  }
}
