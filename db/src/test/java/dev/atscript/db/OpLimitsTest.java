package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.db.Rows.Changed;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The operators of a patch on numbers with limits: the cases the TypeScript adapters share. With a
 * {@code LIVE_DATABASE}, in that one.
 */
class OpLimitsTest {
  record Any(Map<String, Object> toMap) implements AtModel {}

  private static final Changed ONE = new Changed(1, 1);
  private static final Changed NONE = new Changed(0, 0);

  private static AtGraph graph;
  private static Database database;
  private static Rows<Any> tanks;

  @BeforeAll
  static void open() throws Exception {
    boolean live = System.getenv("LIVE_DATABASE") != null;
    Path dir = live ? Path.of(System.getProperty("tables.dir")) : SqliteTables.DIR;
    graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    database =
        live
            ? TableReaderTest.live("0")
            : new JdbcDatabase(
                SqliteTables.source("?foreign_keys=true&transaction_mode=IMMEDIATE&busy_timeout=20000"),
                null,
                TableReaderTest.CIPHER);
    tanks = rows("Tank");
  }

  private static Rows<Any> rows(String type) {
    return Rows.of(
        new AtType<>(Any.class, graph.type("limits.as", type), row -> new Any(Values.object(row))),
        database);
  }

  @BeforeEach
  void none() {
    tanks.removeMany(Map.of());
  }

  private static Map<String, Object> patch(Object... pairs) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      out.put((String) pairs[i], pairs[i + 1]);
    }
    return out;
  }

  private static void tank(int id, Object... more) {
    Map<String, Object> row =
        patch(
            "id", id, "code", "c" + id, "group", "a", "hours", 20, "free", 20, "tags", List.of("x"));
    row.putAll(patch(more));
    tanks.insert(row);
  }

  private static Map<String, Object> inc(Object by) {
    return Map.of("$inc", by);
  }

  private static Map<String, Object> dec(Object by) {
    return Map.of("$dec", by);
  }

  private static Map<String, Object> mul(Object by) {
    return Map.of("$mul", by);
  }

  private static Object at(int id, String path) {
    Object value = Values.at(tanks.first(Map.of("id", id)).orElseThrow().toMap(), path);
    return value instanceof Number n ? n.doubleValue() : value;
  }

  private static List<Object> column(String field) {
    List<Object> out = new ArrayList<>();
    tanks
        .find(Map.of(), Take.ALL.by("id"))
        .forEach(
            row ->
                out.add(row.toMap().get(field) instanceof Number n ? (Object) n.longValue() : null));
    return out;
  }

  /** The operator is refused as the value it would store is, but for that value itself. */
  private static List<ValidationError> refusedLike(
      Map<String, Object> patch, Map<String, Object> plain) {
    List<ValidationError> got =
        assertThrows(ValidationException.class, () -> tanks.update(patch)).errors();
    List<ValidationError> expected =
        assertThrows(ValidationException.class, () -> tanks.update(plain)).errors();
    assertEquals(expected.size(), got.size());
    for (int i = 0; i < got.size(); i++) {
      ValidationError one = got.get(i);
      Map<String, Object> limit = new HashMap<>(expected.get(i).params());
      assertTrue(limit.remove("actual") instanceof Number);
      assertEquals(expected.get(i).path(), one.path());
      assertEquals("FIELD_OP_" + expected.get(i).code(), one.code());
      assertEquals(limit, one.params());
      assertEquals(expected.get(i).custom(), one.custom());
      if (one.custom()) {
        assertEquals(expected.get(i).message(), one.message());
      } else {
        assertTrue(one.message().startsWith("The result must be "), one.message());
      }
    }
    return got;
  }

  // ── One row ───────────────────────────────────────────────────────────────

  @Test
  void aResultPastALimitIsRefusedWithTheLimit() {
    tank(1);
    ValidationError error =
        refusedLike(patch("id", 1, "hours", inc(21), "free", 1), patch("id", 1, "hours", 41)).get(0);
    assertEquals("hours: The result must be at most 40", error.toString());
    refusedLike(patch("id", 1, "hours", dec(21)), patch("id", 1, "hours", -1));
    refusedLike(patch("id", 1, "hours", mul(3)), patch("id", 1, "hours", 60));
    refusedLike(patch("id", 1, "hours", mul(-1)), patch("id", 1, "hours", -20));
    assertEquals(20.0, at(1, "hours"));
    assertEquals(20.0, at(1, "free"));
    assertEquals(0.0, at(1, "version"));
  }

  @Test
  void aResultOnTheLimitIsStored() {
    tank(1);
    assertEquals(ONE, tanks.update(patch("id", 1, "hours", inc(20))));
    assertEquals(40.0, at(1, "hours"));
    assertEquals(1.0, at(1, "version"));
    assertEquals(ONE, tanks.update(patch("id", 1, "hours", dec(40))));
    assertEquals(0.0, at(1, "hours"));
    assertEquals(ONE, tanks.update(patch("id", 1, "hours", mul(0))));
  }

  @Test
  void aMissingRowIsAMissingRow() {
    assertEquals(NONE, tanks.update(patch("id", 9, "hours", inc(99))));
    assertEquals(NONE, tanks.update(patch("code", "no", "hours", inc(1))));
  }

  @Test
  void aRowNamedByAUniqueField() {
    tank(1);
    refusedLike(patch("code", "c1", "hours", inc(21)), patch("id", 1, "hours", 41));
    assertEquals(ONE, tanks.update(patch("code", "c1", "hours", inc(20))));
    assertEquals(List.of(40L), column("hours"));
  }

  @Test
  void aStaleVersionIsOneWhateverTheResult() {
    tank(1);
    for (int by : new int[] {99, 1}) {
      RequestException stale =
          assertThrows(
              RequestException.class,
              () -> tanks.update(patch("id", 1, "hours", inc(by), "$cas", Map.of("version", 7))));
      assertEquals(409, stale.status());
    }
    Map<String, Object> version = Map.of("version", 0);
    refusedLike(patch("id", 1, "hours", inc(99), "$cas", version), patch("id", 1, "hours", 119));
    assertEquals(ONE, tanks.update(patch("id", 1, "hours", inc(1), "$cas", version)));
    assertEquals(21.0, at(1, "hours"));
    assertEquals(1.0, at(1, "version"));
  }

  @Test
  void fractionsAndLimitsThatAreNoValues() {
    tank(1, "share", 0.1, "open", 5, "small", 32_000, "maybe", 10);
    assertEquals(ONE, tanks.update(patch("id", 1, "share", inc(0.9))));
    assertEquals(1.0, at(1, "share"));
    refusedLike(patch("id", 1, "share", inc(0.5)), patch("id", 1, "share", 1.5));
    refusedLike(patch("id", 1, "open", inc(5)), patch("id", 1, "open", 10));
    refusedLike(patch("id", 1, "open", dec(5)), patch("id", 1, "open", 0));
    assertEquals(ONE, tanks.update(patch("id", 1, "open", mul(1.5))));
    assertEquals(7.5, at(1, "open"));
    refusedLike(patch("id", 1, "small", inc(100_000)), patch("id", 1, "small", 132_000));
    assertEquals(ONE, tanks.update(patch("id", 1, "small", dec(64_000))));
    assertEquals(-32_000.0, at(1, "small"));
    assertEquals(
        "At most fifty",
        refusedLike(patch("id", 1, "maybe", inc(41)), patch("id", 1, "maybe", 51)).get(0).message());
  }

  @Test
  void aFieldOfAnObjectAlsoBesideAListOperator() {
    tank(1, "stats", Map.of("stock", 3, "note", "n"));
    Map<String, Object> four = Map.of("stock", dec(4));
    Map<String, Object> below = patch("id", 1, "stats", Map.of("stock", -1));
    refusedLike(patch("id", 1, "stats", four), below);
    Map<String, Object> more = Map.of("$insert", List.of("y"));
    refusedLike(patch("id", 1, "tags", more, "stats", four), below);
    assertEquals(3.0, at(1, "stats.stock"));
    assertEquals(List.of("x"), at(1, "tags"));
    assertEquals(
        ONE, tanks.update(patch("id", 1, "tags", more, "stats", Map.of("stock", dec(3)))));
    assertEquals(0.0, at(1, "stats.stock"));
    assertEquals("n", at(1, "stats.note"));
    assertEquals(List.of("x", "y"), at(1, "tags"));
  }

  @Test
  void anEmptyFieldCountsAsZero() {
    tank(1);
    refusedLike(patch("id", 1, "maybe", inc(99)), patch("id", 1, "maybe", 99));
    refusedLike(patch("id", 1, "open", mul(2)), patch("id", 1, "open", 0));
    refusedLike(
        patch("id", 1, "stats", Map.of("stock", dec(1))),
        patch("id", 1, "stats", Map.of("stock", -1)));
    assertEquals(0.0, at(1, "version"));
    assertEquals(
        ONE,
        tanks.update(
            patch("id", 1, "share", inc(1), "small", dec(5), "maybe", inc(5), "open", inc(5))));
    assertEquals(1.0, at(1, "share"));
    assertEquals(-5.0, at(1, "small"));
    assertEquals(5.0, at(1, "maybe"));
    assertEquals(5.0, at(1, "open"));
  }

  @Test
  void timesZeroIsRefusedWhereZeroIsWithoutARow() {
    ValidationException refused =
        assertThrows(
            ValidationException.class, () -> tanks.update(patch("id", 9, "open", mul(0))));
    assertEquals("open", refused.errors().get(0).path());
    assertEquals("EXCLUSIVE_MIN", refused.errors().get(0).code());
  }

  @Test
  void callsAtTheSameTimeNeverPassTheLimitTogether() throws Exception {
    for (Map<String, Object> key : List.of(patch("id", 1), patch("code", "c1"))) {
      none();
      tank(1, "hours", 0);
      Map<String, Object> patch = new LinkedHashMap<>(key);
      patch.put("hours", inc(10));
      List<String> results = atOnce(10, () -> tanks.update(patch));
      assertEquals(4, Collections.frequency(results, "1"), results.toString());
      assertEquals(6, Collections.frequency(results, "FIELD_OP_MAX"), results.toString());
      assertEquals(List.of(40L), column("hours"));
    }
  }

  private static List<String> atOnce(int times, Callable<Changed> work) throws Exception {
    ExecutorService threads = Executors.newFixedThreadPool(times);
    try {
      Callable<String> answer =
          () -> {
            try {
              return String.valueOf(work.call().matched());
            } catch (ValidationException e) {
              return e.errors().get(0).code();
            } catch (RequestException e) {
              return String.valueOf(e.body().get("code"));
            }
          };
      List<String> out = new ArrayList<>();
      for (Future<String> one : threads.invokeAll(Collections.nCopies(times, answer))) {
        out.add(one.get());
      }
      return out;
    } finally {
      threads.shutdown();
    }
  }

  // ── Several rows ──────────────────────────────────────────────────────────

  private static Map<String, Object> send(List<Map<String, Object>> patches) {
    return new TableWriter(AtTable.of(graph.type("limits.as", "Tank")), database)
        .update(patches, ReadRules.ALL, WriteRules.ALL);
  }

  @Test
  void aListNamesTheRowAndTakesTheOthersBack() {
    tank(1);
    tank(2, "hours", 30);
    tank(3);
    ValidationException refused =
        assertThrows(
            ValidationException.class,
            () ->
                send(
                    List.of(
                        patch("id", 1, "hours", inc(11)),
                        patch("id", 2, "hours", inc(11)),
                        patch("id", 3, "hours", inc(11)))));
    assertEquals("[1].hours: The result must be at most 40", refused.getMessage());
    assertEquals(List.of(20L, 30L, 20L), column("hours"));
    assertEquals(
        Map.of("matchedCount", 4L, "modifiedCount", 4L),
        send(
            List.of(
                patch("id", 1, "free", 1),
                patch("id", 1, "hours", inc(20)),
                patch("id", 9, "hours", inc(20)),
                patch("id", 1, "hours", dec(5), "free", inc(1)),
                patch("id", 2, "free", 7))));
    assertEquals(List.of(35L, 30L, 20L), column("hours"));
    assertEquals(List.of(2L, 7L, 20L), column("free"));
  }

  private static void four() {
    tank(1);
    tank(2, "hours", 30);
    tank(3, "hours", 10);
    tank(4, "hours", 39, "group", "b");
  }

  private static void refusedAll(
      Map<String, Object> filter, Map<String, Object> patch, Take take, String message) {
    ValidationException refused =
        assertThrows(ValidationException.class, () -> tanks.updateMany(filter, patch, take));
    assertEquals(message, refused.getMessage());
  }

  @Test
  void oneOfManyRowsRefusesAll() {
    four();
    String most = "hours: The result must be at most 40";
    refusedAll(Map.of("group", "a"), patch("hours", inc(11), "free", 1), Take.ALL, most);
    assertEquals(List.of(20L, 30L, 10L, 39L), column("hours"));
    assertEquals(20.0, at(1, "free"));
    assertEquals(
        new Changed(3, 3), tanks.updateMany(Map.of("group", "a"), patch("hours", inc(10))));
    assertEquals(List.of(30L, 40L, 20L, 39L), column("hours"));
    assertEquals(
        new Changed(2, 2),
        tanks.updateMany(Map.of("hours", Map.of("$lte", 30)), patch("hours", inc(10))));
    assertEquals(List.of(40L, 40L, 30L, 39L), column("hours"));
    assertEquals(4, tanks.updateMany(Map.of(), patch("hours", mul(0))).matched());
    assertEquals(List.of(0L, 0L, 0L, 0L), column("hours"));
    assertEquals(NONE, tanks.updateMany(Map.of("group", "none"), patch("hours", inc(99))));
  }

  @Test
  void emptyFieldsOfManyRowsCountAsZero() {
    four();
    tanks.update(patch("id", 1, "maybe", 10));
    assertEquals(4, tanks.updateMany(Map.of(), patch("maybe", inc(5))).matched());
    assertEquals(List.of(15L, 5L, 5L, 5L), column("maybe"));
    Map<String, Object> others = Map.of("id", Map.of("$gt", 1));
    tanks.updateMany(others, patch("maybe", null));
    refusedAll(others, patch("maybe", inc(99)), Take.ALL, "maybe: At most fifty");
    assertTrue(column("maybe").subList(1, 4).stream().allMatch(Objects::isNull));
  }

  @Test
  void onlyThePickedRowsCount() {
    four();
    assertEquals(
        2, tanks.updateMany(Map.of(), patch("hours", inc(20)), Take.first(2).by("hours")).matched());
    assertEquals(List.of(40L, 30L, 30L, 39L), column("hours"));
    refusedAll(
        Map.of(), patch("hours", inc(1)), Take.first(1).byDescending("hours"),
        "hours: The result must be at most 40");
    assertEquals(List.of(40L, 30L, 30L, 39L), column("hours"));
  }

  @Test
  void manyRowsWithAListOperator() {
    four();
    Map<String, Object> more = Map.of("$insert", List.of("y"));
    refusedAll(
        Map.of("group", "a"), patch("tags", more, "hours", inc(11)), Take.ALL,
        "hours: The result must be at most 40");
    assertEquals(List.of(20L, 30L, 10L, 39L), column("hours"));
    assertEquals(List.of("x"), at(1, "tags"));
    assertEquals(
        3, tanks.updateMany(Map.of("group", "a"), patch("tags", more, "hours", inc(10))).matched());
    assertEquals(List.of(30L, 40L, 20L, 39L), column("hours"));
    assertEquals(List.of("x", "y"), at(3, "tags"));
  }

  @Test
  void callsForManyRowsAtTheSameTimeNeverPassTheLimitTogether() throws Exception {
    tank(3, "hours", 10);
    List<String> results =
        atOnce(6, () -> tanks.updateMany(Map.of("id", 3), patch("hours", inc(10))));
    long written = Collections.frequency(results, "1");
    assertTrue(written > 0 && written <= 3, results.toString());
    assertFalse(results.contains("0"), results.toString());
    assertEquals(List.of(10 + 10 * written), column("hours"));
  }

  // ── What cannot be read ───────────────────────────────────────────────────

  private static void refusedUnread(
      String path, String type, Map<String, Object> patch, ReadRules reads, WriteRules writes) {
    TableWriter writer = new TableWriter(AtTable.of(graph.type("limits.as", type)), database);
    for (Object body : List.of(patch, List.of(patch, patch("id", 1)))) {
      RequestException refused =
          assertThrows(RequestException.class, () -> writer.update(body, reads, writes));
      assertEquals(400, refused.status());
      assertEquals("FIELD_OP_UNREADABLE", refused.body().get("code"));
      assertEquals(Map.of("field", path), refused.body().get("params"));
    }
  }

  @Test
  void anOperatorDoesNotTellAWriteOnlyNumber() {
    for (int by : new int[] {1, 5000}) {
      for (int id : new int[] {1, 999_999}) {
        refusedUnread("pin", "Hand", patch("id", id, "pin", inc(by)), ReadRules.ALL, WriteRules.ALL);
      }
      Map<String, Object> hands = Map.of("$update", List.of(patch("id", 1, "pin", dec(by))));
      refusedUnread("hands.pin", "Crew", patch("id", 1, "hands", hands), ReadRules.ALL, WriteRules.ALL);
    }
    // (the application itself knows it)
    assertEquals(NONE, rows("Hand").update(patch("id", 999_999, "pin", inc(1))));
  }

  @Test
  void norOneThatIsHiddenFromTheClient() {
    ReadRules without =
        new ReadRules() {
          @Override
          public boolean visible(String path) {
            return !path.equals("hours");
          }
        };
    List<String> taken = new ArrayList<>();
    WriteRules takes =
        new WriteRules() {
          @Override
          public boolean takesHidden() {
            return true;
          }

          @Override
          public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
            taken.forEach(row::remove);
            row.put("maybe", inc(1));
            return row;
          }
        };
    tank(1);
    refusedUnread("hours", "Tank", patch("id", 1, "hours", inc(1)), without, takes);
    TableWriter writer = new TableWriter(AtTable.of(graph.type("limits.as", "Tank")), database);
    // (a plain value tells nothing, nor does what the rules add or take out)
    writer.update(patch("id", 1, "hours", 7), without, takes);
    assertEquals(7.0, at(1, "hours"));
    taken.add("hours");
    writer.update(patch("id", 1, "hours", inc(1)), without, takes);
    assertEquals(7.0, at(1, "hours"));
    assertEquals(2.0, at(1, "maybe"));
  }
}
