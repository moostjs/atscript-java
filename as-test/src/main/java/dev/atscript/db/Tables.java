package dev.atscript.db;

import com.mongodb.client.MongoClient;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;

/** What the tests do to tables beside the requests of clients: by filter, and with no rules. */
public final class Tables {
  private final Database database;

  public Tables(Database database) {
    this.database = database;
  }

  /** Stores rows as the server itself may: as a client does, with no rules. */
  public Map<String, Object> insert(AtTable table, Object rows) {
    return new TableWriter(table, database).insert(rows, null, ReadRules.ALL, WriteRules.ALL);
  }

  public void insertAll(AtTable table, Object rows) {
    if (rows instanceof List<?> list && !list.isEmpty()) {
      insert(table, list);
    }
  }

  /** Changes the row a patch names. */
  public Map<String, Object> update(AtTable table, Map<String, Object> patch) {
    return new TableWriter(table, database).update(patch, ReadRules.ALL, WriteRules.ALL);
  }

  /** Stores a whole row in place of the one with its key. */
  public Map<String, Object> replace(AtTable table, Map<String, Object> row) {
    return new TableWriter(table, database).replace(row, ReadRules.ALL, WriteRules.ALL);
  }

  /** Stores the rows that are not there yet. */
  public Map<String, Object> insertNew(AtTable table, Object rows) {
    return new TableWriter(table, database)
        .insert(rows, "$onConflict=ignore", ReadRules.ALL, WriteRules.ALL);
  }

  public long delete(AtTable table, Map<String, Object> filter) {
    RowWriters writers =
        new RowWriters(database, Clock.systemUTC(), () -> UUID.randomUUID().toString());
    return writers.of(table).references().remove(checked(table, filter), false);
  }

  public long count(AtTable table, Map<String, Object> filter) {
    return RowStore.of(table, database).count(checked(table, filter));
  }

  /**
   * What a client gets for a filter and controls, given as they are and not as a query string. (Only
   * so can there be totals of all rows.)
   */
  public Object query(AtTable table, Map<String, Object> filter, Map<String, Object> controls) {
    Map<String, Object> parsed = new LinkedHashMap<>();
    parsed.put("filter", filter);
    parsed.put("controls", new LinkedHashMap<>(controls));
    parsed.put("insights", Map.of());
    TableReader reader =
        new TableReader(table, database, List.of(), () -> null, (rows, fields) -> {}, null, null);
    return reader.query(parsed, ReadRules.ALL, ActionRules.ALL, kept -> {});
  }

  /** All rows, in the order of the primary key. */
  public List<Map<String, Object>> all(AtTable table) {
    return find(table, Map.of(), Map.of());
  }

  /** The rows that match. No rule restricts what the filter may name. */
  public List<Map<String, Object>> find(
      AtTable table, Map<String, Object> filter, Map<String, Object> sort) {
    RowSource source = RowSource.of(table, database);
    Condition where = source.where(filter, ReadRules.ALL);
    return source
        .find(
            List.copyOf(table.columns().values()), List.of(), where,
            source.sorting.pageOrder(sort), null, null)
        .rows();
  }

  /** The ids of an action, by the fields the client named and not those it is known by. */
  public static List<Map<String, Object>> named(ActionRun run) {
    return run.given();
  }

  /** All an action has read of a row. */
  public static Map<String, Object> values(ActionRow row) {
    return row.values;
  }

  private static Map<String, Object> checked(AtTable table, Map<String, Object> filter) {
    if (!filter.isEmpty()) {
      table.gate().values(filter);
    }
    return filter;
  }

  public <T> T transaction(java.util.function.Supplier<T> work) {
    return database.transaction(work);
  }

  /** A trigger that writes two rows of its own, in a table with numbers of its own, for each write. */
  public void audit(AtTable table) {
    String two = "INSERT INTO rv_audit (what) VALUES ('w'), ('w')";
    if (table.dialect() instanceof MssqlDialect) {
      run("CREATE TABLE rv_audit (id INT IDENTITY PRIMARY KEY, what NVARCHAR(10))");
      // (it fires for a statement that writes no row, and tells how many it wrote itself)
      run("CREATE TRIGGER rv_audit_w ON " + table.name() + " AFTER INSERT, UPDATE, DELETE AS " + two);
      return;
    }
    if (table.dialect() instanceof PostgresDialect) {
      run("CREATE TABLE rv_audit (id SERIAL PRIMARY KEY, what TEXT)");
      run("CREATE OR REPLACE FUNCTION rv_audit_row() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
          + two + "; RETURN NULL; END $$");
      run("CREATE TRIGGER rv_audit_w AFTER INSERT OR UPDATE OR DELETE ON " + table.name()
          + " FOR EACH ROW EXECUTE FUNCTION rv_audit_row()");
      return;
    }
    boolean sqlite = table.dialect() instanceof SqliteDialect;
    run("CREATE TABLE rv_audit (id INTEGER PRIMARY KEY "
        + (sqlite ? "AUTOINCREMENT" : "AUTO_INCREMENT") + ", what VARCHAR(10))");
    for (String on : List.of("INSERT", "UPDATE", "DELETE")) {
      run("CREATE TRIGGER rv_audit_" + on + " AFTER " + on + " ON " + table.name() + " FOR EACH ROW "
          + (sqlite ? "BEGIN " + two + "; END" : two));
    }
  }

  /** How many rows that trigger wrote. */
  public long audited() {
    return database.count(new Sql("SELECT COUNT(*) FROM rv_audit", List.of()));
  }

  /** Puts a rule into the database itself: a trigger, or by {@code client} the validator of a collection. */
  public void refuseNegative(AtTable table, String column, String words, MongoClient client) {
    String name = table.name();
    if (database instanceof MongoDatabase mongo) {
      Document not = new Document("$exists", false);
      String of = mongo.collection(name).getNamespace().getDatabaseName();
      client.getDatabase(of).runCommand(
          new Document("collMod", name)
              .append(
                  "validator",
                  new Document(
                      "$or",
                      List.of(
                          new Document(column, new Document("$gte", 0)),
                          new Document(column, not)))));
      return;
    }
    if (table.dialect() instanceof PostgresDialect) {
      run("CREATE OR REPLACE FUNCTION own_rule() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW."
          + column + " < 0 THEN RAISE EXCEPTION '" + words + "'; END IF; RETURN NEW; END $$");
      run("CREATE TRIGGER own_rule BEFORE INSERT OR UPDATE ON " + name
          + " FOR EACH ROW EXECUTE FUNCTION own_rule()");
      return;
    }
    if (table.dialect() instanceof MssqlDialect) {
      run("CREATE TRIGGER own_rule ON " + name + " AFTER INSERT, UPDATE AS BEGIN SET NOCOUNT ON;"
          + " IF EXISTS (SELECT 1 FROM inserted WHERE " + column + " < 0) THROW 50000, '" + words
          + "', 1; END");
      return;
    }
    boolean sqlite = table.dialect() instanceof SqliteDialect;
    for (String on : List.of("INSERT", "UPDATE")) {
      String when = "NEW." + column + " < 0";
      run("CREATE TRIGGER own_rule_" + on + " BEFORE " + on + " ON " + name
          + (sqlite
              ? " WHEN " + when + " BEGIN SELECT RAISE(ABORT, '" + words + "'); END"
              : " FOR EACH ROW BEGIN IF " + when + " THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = '"
                  + words + "'; END IF; END"));
    }
  }

  /** Sets a column of the row with this id, in the transaction of the caller and past all rules. */
  public void set(AtTable table, Object id, String field, Object value) {
    if (database instanceof MongoDatabase mongo) {
      mongo
          .collection(table.name())
          .updateOne(
              mongo.session(),
              new Document("id", id),
              new Document("$set", new Document(field, value)));
      return;
    }
    database.update(
        new Sql(
            "UPDATE " + table.quoted() + " SET " + Sql.quote(field) + " = ? WHERE \"id\" = ?",
            List.of(value, id)));
  }

  private void run(String sql) {
    database.update(new Sql(sql, List.of()));
  }

  // ── MongoDB ───────────────────────────────────────────────────────────────

  public boolean documents() {
    return database instanceof MongoDatabase;
  }

  /** Stores a document as it is. */
  public void insertRaw(String collection, Map<String, Object> row) {
    Document document = new Document();
    row.forEach((name, value) -> document.put(name, MongoValues.plain(value)));
    ((MongoDatabase) database).collection(collection).insertOne(document);
  }

  /** A document as it is stored. */
  public Map<String, Object> raw(String collection, Object id) {
    Document found =
        ((MongoDatabase) database).collection(collection).find(new Document("id", id)).first();
    found.remove("_id");
    return found;
  }

  /** Stores a value in a document as it is. */
  public void setRaw(String collection, Object id, String field, Object value) {
    ((MongoDatabase) database)
        .collection(collection)
        .updateOne(new Document("id", id), new Document("$set", new Document(field, value)));
  }

  /** How often each index of a collection was used. */
  public Map<String, Object> indexUses(String collection) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (Document index :
        ((MongoDatabase) database)
            .collection(collection)
            .aggregate(List.of(new Document("$indexStats", new Document())))) {
      out.put(index.getString("name"), ((Document) index.get("accesses")).get("ops"));
    }
    return out;
  }
}
