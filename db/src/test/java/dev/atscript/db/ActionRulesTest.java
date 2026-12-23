package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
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

/** What a request may not see or run, it does not see or run through an action. */
class ActionRulesTest {
  private static final Path DIR = Path.of("../conformance/golden/tables");

  /** Sees the gold customers, and not where they live. */
  private static final ReadRules GOLD =
      new ReadRules() {
        @Override
        public boolean visible(String path) {
          return !path.equals("address.city") && !path.equals("email");
        }

        @Override
        public Map<String, Object> scope() {
          return Map.of("level", "gold");
        }
      };

  private static final ActionRules NO_SECRET =
      new ActionRules() {
        @Override
        public boolean allows(String action) {
          return !action.equals("secret");
        }
      };

  private final List<Object> cities = new ArrayList<>();
  private TableActionsTest.Rows rows;
  private TableReader reader;

  @BeforeEach
  void open() throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden =
        Values.object(AtJson.parse(Files.readString(DIR.resolve("actions.json"))));
    List<?> stored = (List<?>) Values.object(golden.get("shop.as#Customer")).get("rows");
    rows = new TableActionsTest.Rows(stored.stream().map(Values::object).toList());
    reader =
        new TableReader(
            AtTable.of(graph.type("shop.as", "Customer")),
            rows,
            List.of(
                TableAction.of(Level.ROW, "open", "Open")
                    .path("/open")
                    .fields("address")
                    .refuse(
                        row -> {
                          cities.add(row.get("address.city"));
                          return null;
                        })
                    .build(),
                TableAction.of(Level.ROWS, "mark", "Mark")
                    .path("/mark")
                    .skipRefused()
                    .queryTarget()
                    .build(),
                TableAction.of(Level.TABLE, "secret", "Secret")
                    .path("/secret")
                    .form("Address", graph.type("shop.as", "Address"))
                    .build()));
  }

  private ActionRun start(String action, Object body) {
    return reader.actions().start(action, body, GOLD, NO_SECRET);
  }

  private static int status(org.junit.jupiter.api.function.Executable request) {
    return assertThrows(RequestException.class, request).status();
  }

  @Test
  void doesNotReachRowsOutOfSight() {
    // (1, 3 and 4 are gold)
    assertEquals(1L, start("open", Map.of("ids", Map.of("id", 1L))).row().integer("id"));
    assertEquals(404, status(() -> start("open", Map.of("ids", Map.of("id", 2L)))));
    ActionRun run =
        start("mark", Map.of("ids", List.of(Map.of("id", 1L), Map.of("id", 2L), Map.of("id", 9L))));
    assertEquals(List.of(Map.of("id", 1L)), run.ids());
    assertEquals(
        List.of(Map.of("id", Map.of("id", 2L)), Map.of("id", Map.of("id", 9L))),
        run.summary().get("skipped"));
    Object all = Map.of("query", Map.of("q", "", "dryRun", true));
    assertEquals(Map.of("matched", 3), start("mark", all).reply());
    assertEquals(
        List.of("open", "mark"), reader.actions().available("1", GOLD, NO_SECRET).get("actions"));
    assertEquals(List.of(), reader.actions().available("2", GOLD, NO_SECRET).get("actions"));
  }

  /** Rows are read once, and only when something about them has to be known. */
  @Test
  void readsRowsOnce() {
    ActionRules gold =
        new ActionRules() {
          @Override
          public Map<String, Object> scope(String action) {
            return Map.of("level", "gold");
          }
        };
    TableActions actions =
        new TableReader(
                reader.table(),
                rows,
                List.of(
                    TableAction.of(Level.ROW, "peek", "Peek").path("/peek").build(),
                    TableAction.of(Level.ROWS, "bulk", "Bulk").path("/bulk").build()))
            .actions();
    Map<String, Object> none = Map.of("ids", Map.of("id", 9L));
    assertEquals(
        Map.of("id", 9L), actions.start("peek", none, ReadRules.ALL, ActionRules.ALL).id());
    assertEquals(0, rows.statements.size());

    Map<String, Object> one = Map.of("ids", Map.of("id", 1L));
    assertEquals(Map.of("id", 1L), actions.start("peek", one, ReadRules.ALL, gold).id());
    assertEquals(1, rows.statements.size());
    for (Map<String, Object> id :
        List.<Map<String, Object>>of(
            Map.of("id", 2L), Map.of("id", 9L), Map.of("email", "c2@example.com"),
            Map.of("email", "none"))) {
      assertEquals(
          404,
          status(() -> actions.start("peek", Map.of("ids", id), ReadRules.ALL, gold)));
    }

    rows.statements.clear();
    List<?> some = List.of(Map.of("id", 1L), Map.of("id", 2L), Map.of("id", 9L));
    RequestException refused =
        assertThrows(
            RequestException.class,
            () -> actions.start("bulk", Map.of("ids", some), ReadRules.ALL, gold));
    assertEquals(some.subList(1, 3), refused.body().get("ids"));
    assertEquals(1, rows.statements.size());
  }

  @Test
  void doesNotReadHiddenFields() {
    start("open", Map.of("ids", Map.of("id", 1L))).row();
    reader.query("$select=id&$actions=true", GOLD, NO_SECRET);
    reader.actions().available("1", GOLD, NO_SECRET);
    assertEquals(5, cities.size());
    cities.forEach(city -> assertNull(city));
    rows.statements.forEach(sql -> assertFalse(sql.toString().contains("city"), sql.toString()));
    // (nor is a row named by a key that is hidden)
    Object byEmail = Map.of("ids", Map.of("email", "c1@example.com"));
    assertEquals(400, status(() -> start("open", byEmail)));
    assertEquals(400, status(() -> start("mark", Map.of("query", Map.of("q", "email=x")))));
  }

  @Test
  void hidesActionsThatAreNotAllowed() {
    TableActions actions = reader.actions();
    assertEquals(3, actions.meta("/", ReadRules.ALL, ActionRules.ALL).size());
    assertEquals(2, actions.meta("/", ReadRules.ALL, NO_SECRET).size());
    actions.form("Address", ActionRules.ALL, id -> null);
    assertEquals(404, status(() -> actions.form("Address", NO_SECRET, id -> null)));
    assertEquals(403, status(() -> start("secret", null)));
    ActionRules none =
        new ActionRules() {
          @Override
          public boolean allows(String action) {
            return false;
          }
        };
    assertEquals("[{\"id\":1}]", AtJson.write(reader.query("$select=id&$limit=1&$actions=true", GOLD, none)));
  }

  @Test
  void refusesDefinitionsThatDoNotFit() {
    TableAction.Builder row = TableAction.of(Level.ROW, "a", "A").path("/a");
    assertThrows(IllegalArgumentException.class, () -> row.refuse(any -> null).build());
    assertThrows(IllegalArgumentException.class, () -> row.fields("id").queryTarget().build());
    TableAction twice = TableAction.of(Level.TABLE, "b", "B").path("/b").asDefault().build();
    TableAction other = TableAction.of(Level.TABLE, "c", "C").path("/c").asDefault().build();
    for (List<TableAction> actions : List.of(List.of(twice, twice), List.of(twice, other))) {
      assertThrows(
          IllegalArgumentException.class,
          () -> new TableReader(reader.table(), rows, actions));
    }
  }
}
