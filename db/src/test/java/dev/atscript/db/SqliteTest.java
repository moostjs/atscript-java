package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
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

/** What the recorded answers of SQLite do not show: several connections, and transactions. */
class SqliteTest {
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
