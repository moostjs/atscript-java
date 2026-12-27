package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import dev.atscript.AtGraph;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Somebody moves a row out of those a user may write, just as this user writes it: the write must not
 * hit it any more. Two transactions at the same time, so only in a {@code LIVE_DATABASE}.
 */
@EnabledIfEnvironmentVariable(named = "LIVE_DATABASE", matches = ".+")
class ScopedWritesTest {
  record Any(Map<String, Object> toMap) implements AtModel {}

  private static final Map<String, Object> TANK =
      Map.of("id", 70, "code", "c70", "group", "a", "hours", 20, "free", 20, "tags", List.of("x"));

  private static AtGraph graph;
  private static Database database;
  private static Rows<Any> tanks;
  private static Rows<Any> crews;
  private static Rows<Any> hands;

  @BeforeAll
  static void open() throws Exception {
    graph = AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    database = TableReaderTest.live("0");
    tanks = rows("Tank");
    crews = rows("Crew");
    hands = rows("Hand");
  }

  private static Rows<Any> rows(String type) {
    return rows("limits.as", type);
  }

  private static Rows<Any> rows(String file, String type) {
    return Rows.of(
        new AtType<>(Any.class, graph.type(file, type), row -> new Any(Values.object(row))),
        database);
  }

  @BeforeEach
  void fill() {
    empty();
    tanks.insert(TANK);
    crews.insert(Map.of("id", 70, "size", 1));
    hands.insert(Map.of("id", 70, "hours", 1, "crewId", 70));
  }

  @AfterEach
  void empty() {
    tanks.removeMany(Map.of("id", 70));
    hands.removeMany(Map.of("crewId", 70));
    crews.removeMany(Map.of("id", 70));
  }

  private static TableWriter writer(String type) {
    return new TableWriter(AtTable.of(graph.type("limits.as", type)), database);
  }

  /** (MySQL collects the keys first when a filter reads the table that is written) */
  @Test
  void manyRowsByAFilterOverTheSameTable() throws Exception {
    Map<String, Object> filter =
        Map.of("hours", 1, "crewId", 70, "crew", Map.of("$some", Map.of("hands", Map.of("$some", Map.of("id", 70)))));
    long hit =
        meanwhile(
            () -> hands.update(Map.of("id", 70, "hours", 2)),
            () -> Map.of("matchedCount", hands.updateMany(filter, Map.of("hours", 3)).matched()));
    assertEquals(0, hit);
    assertEquals(2, hours(hands));
    assertEquals(1, hands.updateMany(Map.of("$and", List.of(Map.of("hours", 2), Map.of("crew", filter.get("crew")))), Map.of("hours", 3)).matched());
    assertEquals(3, hours(hands));
  }

  @Test
  void aRowRemovedThroughAView() throws Exception {
    Rows<Any> tickets = rows("views.as", "Ticket");
    Object id =
        tickets.insert(
            Map.of(
                "code", "scoped", "title", "mine", "estimate", 1, "detail", Map.of(), "items", List.of()));
    try {
      TableWriter view = new TableWriter(AtTable.of(graph.type("views.as", "TicketRow")), database);
      ReadRules mine = only("title", "mine");
      assertEquals(
          0,
          meanwhile(
              () -> tickets.update(Map.of("id", id, "title", "theirs")),
              () -> view.remove(String.valueOf(id), mine, WriteRules.ALL)));
      assertEquals("theirs", tickets.first(Map.of("id", id)).orElseThrow().toMap().get("title"));
    } finally {
      tickets.removeMany(Map.of("id", id));
    }
  }

  private static ReadRules only(String field, Object value) {
    return new ReadRules() {
      @Override
      public Map<String, Object> scope() {
        return Map.of(field, value);
      }
    };
  }

  /** How many rows a write hits that begins while the transaction that moves the row is still open. */
  private static long meanwhile(Runnable move, Supplier<Map<String, Object>> write) throws Exception {
    CountDownLatch moved = new CountDownLatch(1);
    CompletableFuture<Void> other =
        CompletableFuture.runAsync(
            () ->
                database.transaction(
                    () -> {
                      move.run();
                      moved.countDown();
                      try {
                        // (long enough for the write to look at the row)
                        Thread.sleep(700);
                      } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                      }
                      return null;
                    }));
    assertTrue(moved.await(20, TimeUnit.SECONDS));
    try {
      return hit(write);
    } catch (RequestException e) {
      // (MariaDB from 11.6.2 on refuses the write instead, and the client sends it again)
      assertTrue(System.getenv("LIVE_DATABASE").startsWith("jdbc:mariadb:"), e.body().toString());
      assertEquals("SERIALIZATION_FAILURE", e.body().get("code"));
      other.get(20, TimeUnit.SECONDS);
      return hit(write);
    } finally {
      other.get(20, TimeUnit.SECONDS);
    }
  }

  private static long hit(Supplier<Map<String, Object>> write) {
    try {
      Map<String, Object> answer = write.get();
      return ((Number) answer.getOrDefault("matchedCount", answer.get("deletedCount"))).longValue();
    } catch (RequestException e) {
      if (e.status() != 404) {
        throw e;
      }
      return 0;
    }
  }

  private static long ofTank(Supplier<Map<String, Object>> write) throws Exception {
    return meanwhile(() -> tanks.update(Map.of("id", 70, "group", "b")), write);
  }

  private static long ofCrew(Supplier<Map<String, Object>> write) throws Exception {
    return meanwhile(() -> crews.update(Map.of("id", 70, "size", 2)), write);
  }

  private static Object hours(Rows<Any> of) {
    return ((Number) of.first(Map.of("id", 70)).orElseThrow().toMap().get("hours")).intValue();
  }

  @Test
  void aPatch() throws Exception {
    ReadRules mine = only("group", "a");
    assertEquals(
        0,
        ofTank(() -> writer("Tank").update(Map.of("id", 70, "hours", 5), mine, WriteRules.ALL)));
    assertEquals(20, hours(tanks));
  }

  @Test
  void aPatchThatCounts() throws Exception {
    Map<String, Object> one = Map.of("$inc", 1);
    ReadRules mine = only("group", "a");
    assertEquals(
        0,
        ofTank(() -> writer("Tank").update(Map.of("id", 70, "hours", one), mine, WriteRules.ALL)));
    assertEquals(20, hours(tanks));
  }

  /** (by a key that is not the primary one) */
  @Test
  void aPatchByAnotherKey() throws Exception {
    ReadRules mine = only("group", "a");
    assertEquals(
        0,
        ofTank(() -> writer("Tank").update(Map.of("code", "c70", "hours", 5), mine, WriteRules.ALL)));
    assertEquals(20, hours(tanks));
  }

  @Test
  void aReplacedRow() throws Exception {
    Map<String, Object> row = new LinkedHashMap<>(TANK);
    row.put("hours", 5);
    ReadRules mine = only("group", "a");
    assertEquals(0, ofTank(() -> writer("Tank").replace(row, mine, WriteRules.ALL)));
    assertEquals(20, hours(tanks));
  }

  @Test
  void aRemovedRow() throws Exception {
    ReadRules mine = only("group", "a");
    assertEquals(0, ofTank(() -> writer("Tank").remove("70", mine, WriteRules.ALL)));
    assertEquals(20, hours(tanks));
  }

  /** (nothing of the row itself is written, and MongoDB has no lock for what is only read) */
  @Test
  void aPatchOfRelatedRowsOnly() throws Exception {
    assumeFalse(database instanceof MongoDatabase);
    Map<String, Object> change = Map.of("$update", List.of(Map.of("id", 70, "hours", 5)));
    ReadRules mine = only("size", 1);
    assertEquals(
        0,
        ofCrew(() -> writer("Crew").update(Map.of("id", 70, "hands", change), mine, WriteRules.ALL)));
    assertEquals(1, hours(hands));
  }
}
