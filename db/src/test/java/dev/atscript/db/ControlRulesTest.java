package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.db.TableAction.Level;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Rules may refuse the controls of a request, or read fewer rows than it asks for. */
class ControlRulesTest {
  private static final Path DIR = Path.of("../conformance/golden/tables");

  /** No {@code $having} and no search, and two rows at most. */
  private final ReadRules rules =
      new ReadRules() {
        @Override
        public String controls(QueryKind kind, Map<String, Object> controls) {
          asked.add(kind);
          for (String control : List.of("$having", "$search")) {
            if (controls.containsKey(control)) {
              return "No " + control + " here";
            }
          }
          if (kind == QueryKind.PAGES) {
            controls.put("$size", 2);
          } else {
            controls.merge(
                "$limit", 2, (most, two) -> Math.min(((Number) most).longValue(), 2));
          }
          return null;
        }
      };

  private static final ReadRules FLAT =
      new ReadRules() {
        @Override
        public boolean nestedTotals() {
          return false;
        }
      };

  private final List<QueryKind> asked = new ArrayList<>();
  private TableReader reader;

  @BeforeEach
  void open() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden =
        Values.object(AtJson.parse(Files.readString(DIR.resolve("actions.json"))));
    List<?> stored = (List<?>) Values.object(golden.get("shop.as#Customer")).get("rows");
    reader =
        new TableReader(
            AtTable.of(graph.type("shop.as", "Customer")),
            new TableActionsTest.Rows(stored.stream().map(Values::object).toList()),
            List.of(
                TableAction.of(Level.ROWS, "mark", "Mark").path("/mark").queryTarget().build()));
  }

  private RequestException refused(org.junit.jupiter.api.function.Executable request) {
    RequestException out = assertThrows(RequestException.class, request);
    assertEquals(400, out.status());
    return out;
  }

  @Test
  void changesHowManyRowsAreRead() {
    assertEquals(2, ((List<?>) reader.query("$select=id", rules)).size());
    assertEquals(2, ((List<?>) reader.query("$select=id&$limit=3", rules)).size());
    assertEquals(1, ((List<?>) reader.query("$select=id&$limit=1", rules)).size());
    assertEquals(2L, reader.pages("$select=id&$size=50", rules).get("itemsPerPage"));
    assertEquals(1L, reader.one("1", "$select=id", rules).get("id"));
    assertEquals(
        List.of(
            QueryKind.QUERY, QueryKind.QUERY, QueryKind.QUERY, QueryKind.PAGES, QueryKind.ONE),
        asked);
  }

  @Test
  void refusesControls() {
    Map<String, Object> body = refused(() -> reader.query("$search=ann", rules)).body();
    assertEquals("No $search here", body.get("message"));
    // (the query of an action is one too)
    Map<String, Object> target = Map.of("query", Map.of("q", "$search=ann", "dryRun", true));
    assertEquals(
        "No $search here",
        refused(() -> reader.actions().start("mark", target, rules, ActionRules.ALL))
            .getMessage());
    // (what is no control is told first)
    asked.clear();
    refused(() -> reader.query("$nope=1", rules));
    assertEquals(List.of(), asked);
  }

  @Test
  void looksAtEachLevelOfTotals() {
    String inner = "$from=($groupBy=level&$select=count(*):n&$having=n>0)&$select=sum(n):t";
    Map<String, Object> body = refused(() -> reader.query(inner, rules)).body();
    assertEquals(List.of(QueryKind.QUERY, QueryKind.NESTED), asked);
    assertEquals("No $having here", body.get("message"));
    assertEquals("$from", Values.object(((List<?>) body.get("errors")).get(0)).get("path"));
  }

  @Test
  void switchesOffTotalsOfTotals() {
    RequestException refusal =
        refused(() -> reader.query("$from=($groupBy=level)&$select=count(*):n", FLAT));
    assertEquals("AGG_NESTED_NOT_SUPPORTED", refusal.body().get("code"));
    for (ReadRules one : List.of(ReadRules.ALL, FLAT)) {
      Map<String, Object> meta = TableMeta.of(reader.table(), "/", one);
      assertEquals(one != FLAT, meta.get("nestedAggregates"));
      List<?> controls = (List<?>) Values.object(meta.get("crud")).get("query");
      assertEquals(one != FLAT, controls.contains("from"));
      assertTrue(controls.contains("groupBy"));
    }
    assertFalse(asked.contains(QueryKind.NESTED));
  }
}
