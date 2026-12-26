package dev.atscript.arbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.RowOwner;
import dev.atscript.db.Rows;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The users of conformance/arbac-users.ts. */
class UserTableTest {
  private static final Path DIR = Path.of("../conformance/golden/users");

  record Row(Map<String, Object> toMap) implements AtModel {}

  @TempDir private Path files;
  private HikariDataSource source;

  /** (a connection made late would write to the folder that is being removed) */
  @AfterEach
  void close() {
    if (source != null) {
      source.close();
    }
  }

  private static AtType<Row> type(String name) throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    return new AtType<>(Row.class, graph.type("users.as", name), row -> new Row(object(row)));
  }

  private Database open() throws IOException {
    Path file = files.resolve("users.db");
    Files.copy(DIR.resolve("users.db"), file, StandardCopyOption.REPLACE_EXISTING);
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE");
    source = new HikariDataSource(config);
    return new JdbcDatabase(source, null, null);
  }

  @Test
  void findsTheRolesTheTypeScriptProviderDoes() throws IOException {
    Database database = open();
    List<?> answers = (List<?>) AtJson.parse(Files.readString(DIR.resolve("answers.json")));
    for (Object raw : answers) {
      List<?> one = (List<?>) raw;
      Map<String, Object> expected = object(one.get(2));
      Subject<Row> user =
          new UserTable<>(type((String) one.get(0)), database).find((String) one.get(1));
      // (an id that can be none is an error there, and nobody's here)
      assertEquals(expected.getOrDefault("roles", List.of()), user.roles(), one::toString);
      Object attributes = expected.get("attributes");
      if (attributes != null && !object(attributes).isEmpty()) {
        object(attributes).values().removeIf(java.util.Objects::isNull);
        assertTrue(
            user.attributes().get().toMap().entrySet().containsAll(object(attributes).entrySet()),
            one::toString);
      }
    }
    assertTrue(answers.size() > 10);
  }

  @Test
  void keepsThemAsLongAsTold() throws IOException {
    Database database = open();
    Rows<Row> staff = Rows.of(type("Staff"), database);
    UserTable<Row> always = new UserTable<>(type("Staff"), database);
    UserTable<Row> kept = always.keeping(Duration.ofHours(1));
    assertEquals(List.of(), kept.find("bob@x").roles());
    assertEquals(List.of(), kept.find("new@x").roles());
    staff.update(Map.of("id", 2, "roles", List.of("clerk")));
    staff.insert(Map.of("id", 9, "email", "new@x", "roles", List.of("lead"), "level", 1));
    assertEquals(List.of("clerk"), always.find("bob@x").roles());
    assertEquals(List.of(), kept.find("bob@x").roles());
    // (who was not there is asked for again)
    assertEquals(List.of("lead"), kept.find("new@x").roles());
    // (a database may take both for the same)
    kept.changed("Bob@x");
    assertEquals(List.of("clerk"), kept.find("bob@x").roles());
    staff.update(Map.of("id", 2, "roles", List.of()));
    UserTable<Row> brief = always.keeping(Duration.ofNanos(1));
    assertEquals(List.of(), brief.find("bob@x").roles());
    staff.update(Map.of("id", 2, "roles", List.of("lead")));
    assertEquals(List.of("lead"), brief.find("bob@x").roles());
  }

  @Test
  void keepsNobodyWhereTheOwnerChanges() throws IOException {
    Database database = open();
    AtGraph graph = AtGraph.parse(Files.readString(Path.of("../conformance/golden/owners/graph.json")));
    AtType<Row> owned =
        new AtType<>(Row.class, graph.type("owned.as", "Customer"), row -> new Row(object(row)));
    Database changing = RowOwner.database(database, () -> RowOwner.ALL);
    UserTable<Row> users = new UserTable<>(owned, changing);
    assertThrows(IllegalArgumentException.class, () -> users.keeping(Duration.ofHours(1)));
    new UserTable<>(owned, database.ofAll()).keeping(Duration.ofHours(1));
    new UserTable<>(type("Staff"), changing).keeping(Duration.ofHours(1));
  }

  @Test
  void aModelHasToSayWhoIsWho() throws IOException {
    Database database = open();
    UserTable<Row> grants = new UserTable<>(type("MemberGrant"), database);
    assertEquals(List.of(), grants.find("writer").roles());
    // (there are two of these: whose roles would it be?)
    assertThrows(IllegalStateException.class, () -> grants.find("reader"));
    Subject<Row> nobody = new UserTable<>(type("Guest"), database).find("x");
    assertThrows(IllegalStateException.class, () -> nobody.attributes().get());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
