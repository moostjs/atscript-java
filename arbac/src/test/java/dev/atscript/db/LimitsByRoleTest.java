package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.ValidationException;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.GovernedTable;
import dev.atscript.arbac.Permissions;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Scope;
import dev.atscript.arbac.Subject;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Whether {@code $inc} on a field with a limit is refused depends on the stored number: it takes the
 * right to read the field, which that to write it is not.
 */
class LimitsByRoleTest {
  private static final Path DIR = Path.of("../conformance/golden/sqlite");
  private static final Scope HIDDEN = Scope.ALL.without("hours");

  private final AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
  private final GovernedTable crews = governed("Crew", "crews");
  private final GovernedTable hands = governed("Hand", "hands");
  private final GovernedTable.Registry registry =
      new GovernedTable.Registry(List.of(crews, hands));
  private final HikariDataSource source;
  private final Database database;

  LimitsByRoleTest(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("tables.db");
    Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl("jdbc:sqlite:" + file);
    source = new HikariDataSource(config);
    database = new JdbcDatabase(source, null, null);
  }

  /** (else the pool may open one more connection, and so make the file again, while it is deleted) */
  @AfterEach
  void close() {
    source.close();
  }

  private GovernedTable governed(String type, String resource) {
    return new GovernedTable(AtTable.of(graph.type("limits.as", type)), resource);
  }

  private static Role<String> role() {
    return Role.<String>named("r")
        .allow("hands", "update")
        .allow("crews", "update", user -> Scope.ALL.nestedWrites("hands"));
  }

  private Object patch(Role<String> role, GovernedTable table, Map<String, Object> patch) {
    Permissions<String> permissions =
        new Permissions<>(
            Arbac.of(role), registry, new Subject<>("u", List.of("r"), () -> "u"));
    return new TableWriter(table.table(), database)
        .update(patch, permissions.reads(table, "update"), permissions.writes(table, "update"));
  }

  private void blind(Role<String> role, GovernedTable table, String path, Map<String, Object> patch) {
    RequestException refused =
        assertThrows(RequestException.class, () -> patch(role, table, patch));
    assertEquals("FIELD_OP_UNREADABLE", refused.body().get("code"));
    assertEquals(Map.of("field", path), refused.body().get("params"));
  }

  private static Map<String, Object> hours(int by) {
    return Map.of("id", 1, "hours", Map.of("$inc", by));
  }

  private static Map<String, Object> inside(int by) {
    return Map.of("id", 1, "hands", Map.of("$update", List.of(hours(by))));
  }

  @Test
  void hiddenFromEveryRead() {
    for (Role<String> role :
        List.of(
            role(),
            role().allow("hands", "query", user -> HIDDEN).allow("hands", "getOne", user -> HIDDEN))) {
      for (int by : new int[] {1, 99}) {
        blind(role, hands, "hours", hours(by));
      }
      patch(role, hands, Map.of("id", 1, "hours", 3));
    }
  }

  @Test
  void shownByOneWayToRead() {
    for (String way : List.of("query", "pages", "getOne", "getOneComposite")) {
      Role<String> role = role().allow("hands", way);
      patch(role, hands, hours(1));
      ValidationException refused =
          assertThrows(ValidationException.class, () -> patch(role, hands, hours(99)));
      assertEquals("FIELD_OP_MAX", refused.errors().get(0).code());
    }
  }

  @Test
  void aFieldOfARelatedRowByTheRightToReadItsTable() {
    for (Role<String> role :
        List.of(
            role().allow("crews", "query"),
            role().allow("crews", "query").allow("hands", "query", user -> HIDDEN))) {
      for (int by : new int[] {1, 99}) {
        blind(role, crews, "hands.hours", inside(by));
      }
    }
    Role<String> reads = role().allow("crews", "query").allow("hands", "query");
    patch(reads, crews, inside(1));
    ValidationException refused =
        assertThrows(ValidationException.class, () -> patch(reads, crews, inside(99)));
    assertEquals("FIELD_OP_MAX", refused.errors().get(0).code());
  }
}
