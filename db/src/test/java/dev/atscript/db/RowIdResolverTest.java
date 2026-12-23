package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.db.TableAction.Level;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Rows are found by ids they had before, and named by them. */
class RowIdResolverTest {
  private static final Path DIR = Path.of("../conformance/golden/tables");

  /** 1, 3 and 4 are gold. */
  private static final ReadRules GOLD =
      new ReadRules() {
        @Override
        public Map<String, Object> scope() {
          return Map.of("level", "gold");
        }
      };

  private static final Map<String, String> OLD =
      Map.of("a@old", "c1@example.com", "b@old", "c1@example.com", "x@old", "c2@example.com");

  private final List<String> asked = new ArrayList<>();
  private RowIdResolver ids = this::current;
  private AtTable table;
  private TableActionsTest.Rows rows;
  private TableReader reader;

  private List<?> current(List<?> sent, RowIdUse use) {
    asked.add(use.purpose() + " " + use.action() + " " + use.level() + " " + AtJson.write(sent));
    return sent.stream()
        .map(
            id ->
                id instanceof Map<?, ?> key && OLD.containsKey(String.valueOf(key.get("email")))
                    ? Map.of("email", OLD.get(key.get("email")))
                    : OLD.containsKey(id) ? Map.of("email", OLD.get(id)) : id)
        .toList();
  }

  @BeforeEach
  void open() throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden =
        Values.object(AtJson.parse(Files.readString(DIR.resolve("actions.json"))));
    List<?> stored = (List<?>) Values.object(golden.get("shop.as#Customer")).get("rows");
    rows = new TableActionsTest.Rows(stored.stream().map(Values::object).toList());
    table = AtTable.of(graph.type("shop.as", "Customer"));
    reader =
        new TableReader(
            table,
            rows,
            List.of(
                TableAction.of(Level.ROW, "open", "Open")
                    .path("/open")
                    .fields("name")
                    .refuse(row -> "Customer 1".equals(row.get("name")) ? "Closed" : null)
                    .build(),
                TableAction.of(Level.ROWS, "mark", "Mark").path("/mark").build(),
                TableAction.of(Level.ROWS, "skim", "Skim").path("/skim").skipRefused().build(),
                TableAction.of(Level.ROWS, "sweep", "Sweep").path("/sweep").inBatches().build()),
            () -> null,
            null,
            null,
            (sent, use) -> ids.resolve(sent, use));
  }

  private static Map<String, Object> email(String email) {
    return Map.of("email", email);
  }

  private ActionRun start(String action, Object ids) {
    return reader.actions().start(action, Map.of("ids", ids), GOLD, ActionRules.ALL);
  }

  private static RequestException refused(org.junit.jupiter.api.function.Executable request) {
    return assertThrows(RequestException.class, request);
  }

  @Test
  void readsTheRowOfAnOldId() {
    assertEquals(1L, reader.one("a@old", "$select=id", GOLD).get("id"));
    assertEquals(1L, reader.one("email=a@old&$select=id", GOLD).get("id"));
    assertEquals(3L, reader.one("3", "$select=id", GOLD).get("id"));
    assertEquals(404, refused(() -> reader.one("x@old", null, GOLD)).status());
    assertEquals(
        List.of("mark", "skim", "sweep"),
        reader.actions().available("a@old", GOLD, ActionRules.ALL).get("actions"));
    assertEquals(
        List.of("mark", "skim", "sweep"),
        reader.actions().availableByKey("email=a@old", GOLD, ActionRules.ALL).get("actions"));
    assertEquals(
        List.of(
            "ONE null null [\"a@old\"]", "ONE null null [{\"email\":\"a@old\"}]",
            "ONE null null [\"3\"]", "ONE null null [\"x@old\"]",
            "AVAILABLE null null [\"a@old\"]", "AVAILABLE null null [{\"email\":\"a@old\"}]"),
        asked);
  }

  /** What is wrong with a request is told before anyone looks for its rows. */
  @Test
  void isAskedAboutValidRequestsOnly() {
    assertEquals(400, refused(() -> reader.one("a@old", "$sort=id", GOLD)).status());
    assertEquals(400, refused(() -> reader.one("name=a", GOLD)).status());
    assertEquals(400, refused(() -> start("open", Map.of("name", "a"))).status());
    assertEquals(400, refused(() -> start("mark", List.of("a@old"))).status());
    assertEquals(List.of(), asked);
  }

  @Test
  void refusesARowByTheIdSent() {
    Map<String, Object> body = refused(() -> start("open", email("a@old"))).body();
    assertEquals(409, body.get("statusCode"));
    assertEquals(email("a@old"), body.get("id"));
    assertEquals(404, refused(() -> start("open", email("x@old"))).status());
  }

  /** Two ids of one row are one row for the program, and two for the client. */
  @Test
  void countsEachIdSent() {
    ActionRun run = start("mark", List.of(email("a@old"), Map.of("id", 3L), email("b@old")));
    assertEquals(List.of(1L, 3L), run.rows().stream().map(row -> row.integer("id")).toList());
    assertEquals(3, run.summary().get("matched"));
    assertEquals(3, run.summary().get("processed"));

    List<Object> some = List.of(email("x@old"), email("a@old"), email("c9@old"), email("b@old"));
    assertEquals(
        List.of(email("x@old"), email("c9@old")),
        refused(() -> start("mark", some)).body().get("ids"));
    Map<String, Object> skipped =
        Map.of(
            "matched", 4,
            "processed", 2,
            "skipped", List.of(Map.of("id", email("x@old")), Map.of("id", email("c9@old"))),
            "failed", List.of());
    assertEquals(skipped, start("skim", some).summary());

    ActionTarget target = start("sweep", some).target();
    assertEquals(4, target.matched());
    for (List<ActionRow> batch : target.batches()) {
      assertEquals(1, batch.size());
      assertEquals(skipped, target.summary());
      target.fail(batch.get(0), "No");
    }
    assertEquals(
        List.of(
            Map.of("id", email("a@old"), "reason", "No"),
            Map.of("id", email("b@old"), "reason", "No")),
        target.summary().get("failed"));
    assertEquals(0, target.summary().get("processed"));
  }

  /** An id that is none is a fault of the server, and no client is told that its own was wrong. */
  @Test
  void checksWhatItIsGiven() {
    for (List<?> wrong :
        List.of(
            List.of(), List.of(1, 2), List.of(Map.of("name", "a")), List.of(List.of()),
            List.of(Map.of("email", Map.of())))) {
      ids = (sent, use) -> wrong;
      assertThrows(IllegalStateException.class, () -> reader.one("1", null, GOLD));
      assertThrows(IllegalStateException.class, () -> start("open", Map.of("id", 1L)));
    }
    ids = (sent, use) -> List.of("1");
    assertEquals(1L, reader.one("a@old", null, GOLD).get("id"));
    assertThrows(IllegalStateException.class, () -> start("open", Map.of("id", 1L)));
    ids = (sent, use) -> List.of(Map.of("id", "1"));
    assertThrows(IllegalStateException.class, () -> start("open", Map.of("id", 1L)));
  }

  @Test
  void removesTheRowOfAnOldId() throws Exception {
    AtTable tasks =
        AtTable.of(
            AtGraph.parse(Files.readString(SqliteTables.DIR.resolve("graph.json")))
                .type("orders.as", "Task"));
    Database database = SqliteTables.open();
    TableWriter writer =
        new TableWriter(
            tasks,
            database,
            (sent, use) -> {
              assertEquals(RowIdUse.Purpose.REMOVE, use.purpose());
              return sent.equals(List.of("old")) ? List.of(1) : sent;
            });
    assertEquals(
        404, refused(() -> writer.remove("older", ReadRules.ALL, WriteRules.ALL)).status());
    assertEquals(
        Map.of("deletedCount", 1L), writer.remove("old", ReadRules.ALL, WriteRules.ALL));
    TableReader left = new TableReader(tasks, database);
    assertEquals(404, refused(() -> left.one("1", null, ReadRules.ALL)).status());
  }
}
