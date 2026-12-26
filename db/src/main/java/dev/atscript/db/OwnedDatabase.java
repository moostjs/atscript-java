package dev.atscript.db;

import java.util.List;
import java.util.function.Supplier;

/** A database for the rows of one owner, or of all on purpose. */
final class OwnedDatabase implements Database {
  private final Database store;

  /** Null where it is not known: then no row of a table with an owner is reached. */
  private final Supplier<RowOwner> owner;

  /** Whether the owner may be another one with each statement. */
  final boolean changes;

  OwnedDatabase(Database store, Supplier<RowOwner> owner) {
    this(store, owner, false);
  }

  OwnedDatabase(Database store, Supplier<RowOwner> owner, boolean changes) {
    this.store = store(store);
    this.owner = owner;
    this.changes = changes;
  }

  /** The database itself, without an owner. */
  static Database store(Database database) {
    return database instanceof OwnedDatabase owned ? owned.store : database;
  }

  /** What tells whose rows are meant, asked for each statement. */
  static Supplier<RowOwner> owner(Database database) {
    return database instanceof OwnedDatabase owned ? owned.owner : () -> null;
  }

  static Database of(Database database, RowOwner owner) {
    // (one that changes is not asked for: there may be no request now)
    if (database instanceof OwnedDatabase owned
        && (owned.changes || OwnedValues.bound(owned.owner))) {
      throw RequestException.noOwner(
          "OWNER_INVALID", "This database is bound to an owner already: start from the one without");
    }
    return new OwnedDatabase(database, () -> owner);
  }

  @Override
  public List<Object[]> select(Sql sql, List<AtColumn> columns) {
    return store.select(sql, columns);
  }

  @Override
  public long count(Sql sql) {
    return store.count(sql);
  }

  @Override
  public long update(Sql sql) {
    return store.update(sql);
  }

  @Override
  public List<Object> insert(Sql sql) {
    return store.insert(sql);
  }

  @Override
  public <T> T transaction(Supplier<T> work) {
    return store.transaction(work);
  }

  @Override
  public boolean inTransaction() {
    return store.inTransaction();
  }

  @Override
  public boolean undoes() {
    return store.undoes();
  }

  @Override
  public FieldCipher cipher() {
    return store.cipher();
  }

  @Override
  public String columnType(AtTable table, AtColumn column) {
    return store.columnType(table, column);
  }
}
