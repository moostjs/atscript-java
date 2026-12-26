package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What the answers compared by {@code conformance/live.ts}, which runs this, do not show. */
@EnabledIfSystemProperty(named = "database.url", matches = "jdbc:sqlserver:.*")
class MssqlTest {
  private static final int FIRST = 900_000_001;

  private static HikariDataSource source;
  private static Database database;
  private static AtTable authors;

  @BeforeAll
  static void open() throws Exception {
    AtGraph graph =
        AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    authors = AtTable.of(graph.type("library.as", "Author"));
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(System.getProperty("database.url"));
    source = new HikariDataSource(config);
    database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
  }

  @AfterAll
  static void close() {
    source.close();
  }

  private static void run(String... statements) throws SQLException {
    try (Connection connection = source.getConnection();
        Statement statement = connection.createStatement()) {
      for (String text : statements) {
        statement.execute(text);
      }
    }
  }

  @BeforeEach
  void rules() throws SQLException {
    String table = Sql.quote(authors.name());
    run(
        "ALTER TABLE " + table + " ADD CONSTRAINT own_check CHECK (name <> 'check')",
        "CREATE TRIGGER own ON " + table + " AFTER INSERT AS BEGIN SET NOCOUNT ON;"
            + " DECLARE @how NVARCHAR(100) = (SELECT TOP 1 name FROM inserted), @none INT;"
            + " IF @how = 'throw' THROW 50001, 'not (this) one', 1;"
            + " IF @how = 'raise' BEGIN RAISERROR('not (this) one', 16, 1); ROLLBACK; END;"
            + " IF @how = 'rollback' ROLLBACK;"
            + " IF @how = 'shown' BEGIN SELECT 1 AS id, 2 AS other; THROW 50001, 'not (this) one', 1; END;"
            + " IF @how = 'caught' BEGIN BEGIN TRY SET @none = 1 / 0; END TRY"
            + " BEGIN CATCH RAISERROR('not (this) one', 16, 1); END CATCH END; END");
  }

  @AfterEach
  void none() throws SQLException {
    String table = Sql.quote(authors.name());
    run(
        "DROP TRIGGER own",
        "ALTER TABLE " + table + " DROP CONSTRAINT own_check",
        "DELETE FROM " + table + " WHERE id >= " + FIRST);
  }

  private static Object insert(int id, String name) {
    return new TableWriter(authors, database)
        .insert(
            new LinkedHashMap<>(Map.of("id", id, "name", name)), null, ReadRules.ALL, WriteRules.ALL);
  }

  private static List<Object> stored() {
    return new TableReader(authors, database)
        .query("id>=" + FIRST + "&$sort=id", ReadRules.ALL) instanceof List<?> rows
        ? rows.stream().<Object>map(row -> ((Map<?, ?>) row).get("name")).toList()
        : List.of();
  }

  private static void refusedByRule(RequestException refused, String said) {
    assertEquals(409, refused.status());
    assertEquals("RULE_VIOLATION", refused.body().get("code"));
    assertTrue(refused.getMessage().contains(said), refused.getMessage());
  }

  /** The client learns that a rule refused, and only the application what it says. */
  @ParameterizedTest
  @CsvSource({
    "throw,not (this) one", "raise,not (this) one", "caught,not (this) one",
    "rollback,ended in the trigger", "check,own_check", "shown,not (this) one"
  })
  void aRuleThatRefusesAnswers409(String how, String said) {
    refusedByRule(assertThrows(RequestException.class, () -> insert(FIRST, how)), said);
    assertEquals(List.of(), stored());
  }

  /** The trigger takes back what came before as well: nothing after it may be stored without that. */
  @ParameterizedTest
  @CsvSource({
    "throw,not (this) one", "raise,not (this) one", "caught,not (this) one",
    "rollback,ended in the trigger", "shown,not (this) one"
  })
  void aTriggerThatEndsTheTransactionEndsItsWork(String how, String said) {
    RequestException refused =
        assertThrows(
            RequestException.class,
            () ->
                database.transaction(
                    () -> {
                      insert(FIRST, "before");
                      assertThrows(RequestException.class, () -> insert(FIRST + 1, how));
                      refusedByRule(
                          assertThrows(RequestException.class, () -> insert(FIRST + 2, "after")),
                          said);
                      return null;
                    }));
    refusedByRule(refused, said);
    assertEquals(List.of(), stored());
    // (the connection is as good as before)
    database.transaction(() -> insert(FIRST, "again"));
    assertEquals(List.of("again"), stored());
  }

  /** What a trigger writes and selects is no answer to the write that set it off. */
  @Test
  void aTriggerThatTalksChangesNoAnswer() throws SQLException {
    String table = Sql.quote(authors.name());
    run(
        "CREATE TRIGGER talks ON " + table + " AFTER INSERT, UPDATE AS BEGIN"
            + " DECLARE @t TABLE (n INT); INSERT INTO @t VALUES (1), (2), (3);"
            + " SELECT 7 AS n; UPDATE @t SET n = 5; END");
    try {
      TableWriter writer = new TableWriter(authors, database);
      Object made =
          writer
              .insert(new LinkedHashMap<>(Map.of("name", "new")), null, ReadRules.ALL, WriteRules.ALL)
              .get("insertedId");
      Map<String, Object> row = new TableReader(authors, database).one(made.toString(), null, ReadRules.ALL);
      assertEquals("new", row.get("name"));
      assertEquals(
          1L,
          ((Number)
                  writer
                      .update(
                          new LinkedHashMap<>(Map.of("id", made, "name", "newer")),
                          ReadRules.ALL,
                          WriteRules.ALL)
                      .get("matchedCount"))
              .longValue());
      run("DELETE FROM " + table + " WHERE id = " + made);
    } finally {
      run("DROP TRIGGER talks");
    }
  }

  /** A CHECK, or a key that is taken, refuses its statement only. */
  @Test
  void anotherErrorLeavesTheTransaction() {
    database.transaction(
        () -> {
          insert(FIRST, "before");
          refusedByRule(
              assertThrows(RequestException.class, () -> insert(FIRST + 1, "check")), "own_check");
          assertThrows(RuntimeException.class, () -> insert(FIRST, "taken"));
          return insert(FIRST + 2, "after");
        });
    assertEquals(List.of("before", "after"), stored());
  }
}
