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

  /** Whose rows they write, asked for each write. */
  final Supplier<RowOwner> owner;

  private final Map<AtTable, RowWriter> known = new ConcurrentHashMap<>();

  /** Those for the rows of all owners, once they are asked for. */
  private volatile RowWriters all;

  RowWriters(Database database, Clock clock, Supplier<String> uuids) {
    this(database, clock, uuids, false);
  }

  RowWriters(Database database, Clock clock, Supplier<String> uuids, boolean own) {
    this.database = database;
    this.clock = clock;
    this.uuids = uuids;
    this.own = own;
    this.owner = OwnedDatabase.owner(database);
  }

  private RowWriters all() {
    RowWriters known = all;
    if (known == null) {
      known =
          new RowWriters(
              new OwnedDatabase(database, () -> RowOwner.ALL), clock, uuids, own);
      known.all = known;
      all = known;
    }
    return known;
  }

  /**
   * That of a table a foreign key leads to or comes from, for the rows of all owners. A foreign key is
   * that of a row, whoever it belongs to: so looks the database after its own keys.
   */
  RowWriter ofAll(AtTable table) {
    return (table.owned() ? all() : this).of(table);
  }

  RowWriter of(AtTable table) {
    RowWriter writer = known.get(table);
    return writer == null
        ? known.computeIfAbsent(table, missing -> new RowWriter(missing, this))
        : writer;
  }
}
