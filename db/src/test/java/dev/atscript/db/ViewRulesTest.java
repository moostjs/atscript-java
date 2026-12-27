package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** What rules do to a view that computes fields and writes to its table. */
class ViewRulesTest {
  /** Has one row, of zeros and texts, or none. */
  private static final class Rows implements Database {
    final List<Sql> statements = new ArrayList<>();
    boolean none;

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      statements.add(sql);
      return none
          ? List.of()
          : List.<Object[]>of(
              columns.stream()
                  .map(column -> column.design().equals("string") ? "x" : (Object) 7L)
                  .toArray());
    }

    @Override
    public long count(Sql sql) {
      return 1;
    }

    @Override
    public long update(Sql sql) {
      statements.add(sql);
      return 1;
    }

    @Override
    public <T> T transaction(Supplier<T> work) {
      return work.get();
    }

    @Override
    public String columnType(AtTable table, AtColumn column) {
      return column.sqlType();
    }
  }

  private final Rows rows = new Rows();

  private static AtTable view(String name) throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    return AtTable.of(AtGraph.parse(Files.readString(graph)).type("views.as", name));
  }

  private static ReadRules rules(Set<String> hidden, Map<String, Object> scope) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return !hidden.contains(path);
      }

      @Override
      public Map<String, Object> scope() {
        return scope;
      }
    };
  }

  /** A computed field would tell what it is computed from. */
  @Test
  void hidesWhatIsComputedFromHiddenFields() throws Exception {
    AtTable table = view("TicketRow");
    List<Set<String>> asked = new ArrayList<>();
    TableReader reader =
        new TableReader(
            table,
            rows,
            List.of(),
            () -> null,
            (found, fields) -> asked.add(Set.copyOf(fields)),
            null,
            null);
    Map<String, Set<String>> gone =
        Map.of(
            "detail.hours", Set.of("card"),
            "detail", Set.of("card", "note"),
            "agentId", Set.of("card"),
            "items", Set.of("sum"),
            "badge", Set.of("badge"),
            "estimate", Set.of("remaining"));
    for (Map.Entry<String, Set<String>> entry : gone.entrySet()) {
      ReadRules rules = rules(Set.of(entry.getKey()), null);
      Map<String, Object> told = TableMeta.of(table, "/tickets", rules);
      String meta = AtJson.write(List.of(told.get("fields"), told.get("type")));
      for (String name : List.of("badge", "card", "sum", "note", "remaining")) {
        boolean hidden = entry.getValue().contains(name);
        assertEquals(hidden, !meta.contains("\"" + name + "\""), entry.getKey() + " " + name);
        if (hidden) {
          assertEquals(
              "Unknown field \"" + name + "\"",
              assertThrows(
                      RequestException.class,
                      () -> reader.query("$select=" + name, rules),
                      entry.getKey())
                  .getMessage());
        }
      }
      asked.clear();
      reader.query("", rules);
      Set<String> served = new java.util.HashSet<>(table.host().names());
      served.removeAll(entry.getValue());
      assertEquals(List.of(served), asked, entry.getKey());
    }
  }

  @Test
  void needsSomethingThatComputes() throws Exception {
    AtTable table = view("TicketRow");
    String told =
        assertThrows(IllegalArgumentException.class, () -> new TableReader(table, rows))
            .getMessage();
    assertTrue(told.contains("(badge, card, sum, note)"), told);
  }

  /** The scope may name what only the view has. */
  @Test
  void removesOnlyRowsTheViewShows() throws Exception {
    TableWriter writer = new TableWriter(view("TicketRow"), rows);
    ReadRules mine = rules(Set.of(), Map.of("agentName", "Ann"));
    assertEquals(Map.of("deletedCount", 1L), writer.remove("7", mine, WriteRules.ALL));
    assertEquals(
        List.of(
            // (nobody moves the row out of the scope between the look and the delete)
            "SELECT \"id\" FROM \"tickets\" WHERE \"id\" = ? LIMIT 1 FOR UPDATE",
            "SELECT \"id\" FROM \"ticket_rows\" WHERE \"id\" = ? AND \"agentName\" = ? LIMIT ?",
            "DELETE FROM \"tickets\" WHERE \"id\" = ?"),
        rows.statements.stream().map(Sql::text).toList());

    rows.statements.clear();
    rows.none = true;
    assertThrows(RequestException.class, () -> writer.remove("7", mine, WriteRules.ALL));
    assertFalse(rows.statements.stream().anyMatch(sql -> sql.text().startsWith("DELETE")));

    rows.statements.clear();
    writer.remove("7", ReadRules.ALL, WriteRules.ALL);
    assertEquals("DELETE FROM \"tickets\" WHERE \"id\" = ?", rows.statements.get(0).text());
  }

  @Test
  void writesOnlyThroughViewsMadeForIt() throws Exception {
    assertThrows(
        IllegalArgumentException.class, () -> new TableWriter(view("AgentLoad"), rows));
  }
}
