package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** What the recorded answers of SQLite do not show: several connections, and transactions. */
class SqliteTest {
  private record Any(Map<String, Object> toMap) implements AtModel {}

  private static AtTable table(String name) throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(SqliteTables.DIR.resolve("graph.json")));
    String[] parts = name.split("#");
    return AtTable.of(graph.type(parts[0], parts[1]));
  }

  private static Map<String, Object> one(Database database, AtTable table, String id) {
    return new TableReader(table, database).one(id, null, ReadRules.ALL);
  }

  /** Each reads the row before it writes: none may write over what another one did meanwhile. */
  @Test
  void transactionsThatWriteWaitForEachOther() throws Exception {
    AtTable table = table("orders.as#Task");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      TableWriter writer = new TableWriter(table, database);
      String field = "closedBy";
      writer.update(
          new LinkedHashMap<>(Map.of("id", 1, field, "")), ReadRules.ALL, WriteRules.ALL);
      ExecutorService threads = Executors.newFixedThreadPool(6);
      List<Future<?>> all = new ArrayList<>();
      for (int i = 0; i < 60; i++) {
        all.add(
            threads.submit(
                () ->
                    database.transaction(
                        () -> {
                          String had = (String) one(database, table, "1").get(field);
                          Map<String, Object> patch = new LinkedHashMap<>();
                          patch.put("id", 1);
                          patch.put(field, had + "x");
                          return writer.update(patch, ReadRules.ALL, WriteRules.ALL);
                        })));
      }
      for (Future<?> each : all) {
        each.get();
      }
      threads.shutdown();
      assertEquals("x".repeat(60), one(database, table, "1").get(field));
    }
  }

  /** A client could try values of a write-only field; the application knows what it does. */
  @Test
  void onlyTheApplicationNamesRowsByWriteOnlyKeys() throws Exception {
    AtTable table = table("shop.as#Customer");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      Clock clock = Clock.systemUTC();
      TableWriter own = TableWriter.own(table, database, clock, () -> "");
      own.update(
          new LinkedHashMap<>(Map.of("id", 1, "token", "one")), ReadRules.ALL, WriteRules.ALL);
      Map<String, Object> patch = Map.of("token", "one", "name", "found");
      assertThrows(
          RequestException.class,
          () ->
              new TableWriter(table, database)
                  .update(new LinkedHashMap<>(patch), ReadRules.ALL, WriteRules.ALL));
      own.update(new LinkedHashMap<>(patch), ReadRules.ALL, WriteRules.ALL);
      assertEquals("found", one(database, table, "1").get("name"));
    }
  }

  /** Transactions of the application begin before the library sees the connection. */
  @Test
  void refusesConnectionsThatDoNotCheckKeys() throws Exception {
    AtTable table = table("orders.as#Task");
    Transactions theirs =
        new Transactions() {
          @Override
          public <T> T run(Supplier<T> work) {
            return work.get();
          }
        };
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, theirs);
      IllegalStateException refused =
          assertThrows(IllegalStateException.class, () -> one(database, table, "1"));
      assertTrue(refused.getMessage().contains("foreign_keys=true"), refused.getMessage());
    }
    try (HikariDataSource source = SqliteTables.source("?foreign_keys=true")) {
      assertEquals(1L, one(new JdbcDatabase(source, theirs), table, "1").get("id"));
    }
  }

  /** The client learns that a rule refused, and only the application what it says. */
  @Test
  void aTriggerThatRefusesAnswers409() throws Exception {
    AtTable table = table("orders.as#Team");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      database.update(
          new Sql(
              "CREATE TRIGGER own BEFORE UPDATE ON teams WHEN NEW.name = 'no'"
                  + " BEGIN SELECT RAISE(ABORT, 'not (this) one'); END",
              List.of()));
      TableWriter writer = new TableWriter(table, database);
      RequestException refused =
          assertThrows(
              RequestException.class,
              () ->
                  writer.update(
                      new LinkedHashMap<>(Map.of("id", 1, "name", "no")),
                      ReadRules.ALL,
                      WriteRules.ALL));
      assertEquals(409, refused.status());
      assertEquals("RULE_VIOLATION", refused.body().get("code"));
      assertEquals("not (this) one", refused.getMessage());
      assertTrue(refused.getCause() instanceof java.sql.SQLException);
      assertFalse(refused.body().toString().contains("this"), refused.body().toString());
      assertEquals(refused.body(), refused.below("team").body());
    }
  }

  /** The trigger takes back what came before as well: nothing after it may be stored without that. */
  @Test
  void aTriggerThatEndsTheTransactionEndsItsWork() throws Exception {
    AtTable table = table("orders.as#Team");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      database.update(
          new Sql(
              "CREATE TRIGGER own BEFORE INSERT ON teams WHEN NEW.id = 902"
                  + " BEGIN SELECT RAISE(ROLLBACK, 'no'); END",
              List.of()));
      TableReader reader = new TableReader(table, database);
      Object before = reader.query("$count", ReadRules.ALL);
      List<RequestException> caught = new ArrayList<>();
      for (boolean goesOn : new boolean[] {false, true}) {
        RequestException refused =
            assertThrows(
                RequestException.class,
                () ->
                    database.transaction(
                        () -> {
                          insert(table, database, 901);
                          try {
                            return insert(table, database, 902);
                          } catch (RequestException e) {
                            if (!goesOn) {
                              throw e;
                            }
                          }
                          caught.add(
                              assertThrows(
                                  RequestException.class, () -> insert(table, database, 903)));
                          return null;
                        }));
        assertEquals("RULE_VIOLATION", refused.body().get("code"));
        assertEquals(before, reader.query("$count", ReadRules.ALL));
      }
      assertEquals("RULE_VIOLATION", caught.get(0).body().get("code"));
      // (the connection is as good as before)
      database.transaction(() -> insert(table, database, 904));
      assertEquals("new", one(database, table, "904").get("name"));
    }
  }

  private static Object insert(AtTable table, Database database, int id) {
    return new TableWriter(table, database).insert(row(id), null, ReadRules.ALL, WriteRules.ALL);
  }

  /** What no request asks for: writes of the application by a filter. */
  @Test
  void theApplicationChangesNoAppendOnlyRowsEither() throws Exception {
    AtTable table = table("writeonce.as#Entry");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      Rows<?> rows = Rows.of(new AtType<>(Any.class, table.type(), row -> new Any(Map.of())), database);
      Map<String, Object> first = Map.of("id", 1);
      for (Executable write :
          List.<Executable>of(
              () -> rows.updateMany(first, Map.of("note", "x")),
              () -> rows.removeMany(first),
              () -> rows.removeMany(Map.of()),
              () -> rows.touch(List.of(first)),
              () -> database.transaction(() -> rows.removeMany(first)))) {
        RequestException refused = assertThrows(RequestException.class, write);
        assertEquals("INSERT_ONLY", refused.body().get("code"));
      }
      database.transaction(
          () ->
              rows.insert(
                  Map.of("id", 101, "accountId", 1, "ref", "new", "amount", new BigDecimal(1))));
      assertEquals(1, rows.count(Map.of("ref", "new")));
    }
  }

  @Test
  void takesBackAllOfAWrite() throws Exception {
    AtTable table = table("orders.as#Team");
    try (HikariDataSource source = SqliteTables.source("")) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      TableReader reader = new TableReader(table, database);
      Object before = reader.query("$count", ReadRules.ALL);
      assertThrows(
          IllegalStateException.class,
          () ->
              database.transaction(
                  () -> {
                    new TableWriter(table, database)
                        .insert(List.of(row(901), row(902)), null, ReadRules.ALL, WriteRules.ALL);
                    throw new IllegalStateException();
                  }));
      assertEquals(before, reader.query("$count", ReadRules.ALL));
    }
  }

  private static Map<String, Object> row(int id) {
    return new LinkedHashMap<>(Map.of("id", id, "name", "new"));
  }
}
