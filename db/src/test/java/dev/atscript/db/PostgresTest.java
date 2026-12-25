package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** What the answers compared by {@code conformance/live.ts}, which runs this, do not show. */
@EnabledIfSystemProperty(named = "database.url", matches = "jdbc:postgresql:.*")
class PostgresTest {
  /** The server answers a COMMIT after an error with ROLLBACK, which is no error to it. */
  @Test
  void aTransactionThatCatchesARefusedWriteFails() throws Exception {
    AtGraph graph =
        AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    AtTable table = AtTable.of(graph.type("library.as", "Author"));
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(System.getProperty("database.url").replace("{part}", "0"));
    try (HikariDataSource source = new HikariDataSource(config)) {
      Database database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
      assertThrows(
          DatabaseException.class,
          () ->
              database.transaction(
                  () -> {
                    insert(table, database, 390_000_021);
                    assertThrows(
                        RequestException.class, () -> insert(table, database, 390_000_021));
                    return null;
                  }));
      assertEquals(
          List.of(), new TableReader(table, database).query("id=390000021", ReadRules.ALL));
    }
  }

  private static void insert(AtTable table, Database database, int id) {
    new TableWriter(table, database)
        .insert(
            new LinkedHashMap<>(Map.of("id", id, "name", "new")),
            null,
            ReadRules.ALL,
            WriteRules.ALL);
  }
}
