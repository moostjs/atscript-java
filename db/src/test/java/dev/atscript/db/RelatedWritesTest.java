package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** What rules keep a request from changing in related rows. */
class RelatedWritesTest {
  private static final String TAG = "FROM \"tags\"";
  private static final String BOOK = "aaaaaaaa-0000-4000-8000-000000000001";

  private final List<String> sent = new ArrayList<>();
  private int transactions;

  /** Rows by the part of a SELECT that asks for them; every write finds one row. */
  private final Map<String, Map<String, Object>> rows = new HashMap<>();

  private final Database database =
      new Database() {
        private Map<String, Object> row(Sql sql) {
          return rows.entrySet().stream()
              .filter(entry -> sql.text().contains(entry.getKey()))
              .map(Map.Entry::getValue)
              .findFirst()
              .orElse(null);
        }

        @Override
        public List<Object[]> select(Sql sql, List<AtColumn> columns) {
          note(sql);
          Map<String, Object> row =
              sql.text().startsWith("INSERT") ? Map.of("id", 7L, "code", "new") : row(sql);
          return row == null
              ? List.of()
              : List.<Object[]>of(columns.stream().map(c -> row.get(c.path())).toArray());
        }

        @Override
        public long count(Sql sql) {
          note(sql);
          return 1;
        }

        @Override
        public long update(Sql sql) {
          note(sql);
          return 1;
        }

        @Override
        public <T> T transaction(Supplier<T> work) {
          transactions++;
          return work.get();
        }

        @Override
        public String columnType(AtTable table, AtColumn column) {
          return "jsonb";
        }

        private void note(Sql sql) {
          sent.add(sql.text() + " " + AtJson.write(sql.params()));
        }
      };

  /** Shows related rows that meet a condition, and hides fields. */
  private static ReadRules rules(Map<String, Map<String, Object>> scopes, String... hidden) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return !Set.of(hidden).contains(path);
      }

      @Override
      public Map<String, Object> scope(String relation) {
        return scopes.get(relation);
      }
    };
  }

  private Map<String, Object> patch(String type, String body, ReadRules reads) throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    AtTable table = AtTable.of(AtGraph.parse(Files.readString(graph)).type("library.as", type));
    return new TableWriter(table, database).update(AtJson.parse(body), reads, WriteRules.ALL);
  }

  /** The statements that contain a text, at least one. */
  private List<String> sent(String part) {
    List<String> out = sent.stream().filter(sql -> sql.contains(part)).toList();
    assertTrue(!out.isEmpty(), () -> part + " in\n" + String.join("\n", sent));
    return out;
  }

  private static final ReadRules CHEAP =
      rules(Map.of("books", Map.of("stock", Map.of("$lt", 5)), "tags", Map.of("label", "open")));

  @Test
  void changesOnlyRowsTheRulesShow() throws Exception {
    rows.put("FROM \"library\".\"books\"", Map.of("id", BOOK, "authorId", 1L));
    patch(
        "Author",
        "{\"id\":1,\"books\":{\"$update\":[{\"id\":\"" + BOOK + "\",\"title\":\"x\"}],"
            + "\"$remove\":[{\"id\":\"" + BOOK + "\"}]}}",
        CHEAP);
    sent("\"library\".\"books\"").forEach(sql -> assertTrue(sql.contains("\"on_stock\" < "), sql));
    sent("UPDATE \"library\".\"books\"");
    sent("DELETE FROM \"library\".\"books\"");
    assertEquals(1, transactions);
  }

  @Test
  void removesOnlyRowsTheRulesShowWhenAllAreReplaced() throws Exception {
    rows.put("FROM \"library\".\"books\"", Map.of("id", BOOK, "authorId", 1L));
    patch("Author", "{\"id\":1,\"books\":{\"$replace\":[]}}", CHEAP);
    sent("\"library\".\"books\"").forEach(sql -> assertTrue(sql.contains("\"on_stock\" < "), sql));
    sent("DELETE FROM \"library\".\"books\"");
  }

  @Test
  void linksNoHiddenRow() {
    RequestException refused =
        assertThrows(
            RequestException.class,
            () ->
                patch(
                    "Book",
                    "{\"id\":\"" + BOOK + "\",\"tags\":{\"$insert\":[{\"code\":\"secret\"}]}}",
                    CHEAP));
    assertEquals("References a non-existent record in \"tags\"", refused.getMessage());
    sent(TAG).forEach(sql -> assertTrue(sql.contains("\"label\" = "), sql));
    assertTrue(sent.stream().allMatch(sql -> sql.startsWith("SELECT")), sent::toString);
  }

  @Test
  void keepsLinksToHiddenRows() throws Exception {
    // (linked with the tag "secret", which the rules hide: nothing is found in "tags")
    rows.put("FROM \"book_tags\"", Map.of("tagCode", "secret"));
    patch("Book", "{\"id\":\"" + BOOK + "\",\"tags\":{\"$replace\":[]}}", CHEAP);
    sent(TAG).forEach(sql -> assertTrue(sql.contains("\"label\" = "), sql));
    assertTrue(sent.stream().noneMatch(sql -> sql.startsWith("DELETE")), sent::toString);
  }

  @Test
  void patchesNoHiddenRowReferredTo() throws Exception {
    rows.put("FROM \"library\".\"books\"", Map.of("id", BOOK, "authorId", 1L));
    patch(
        "Book",
        "{\"id\":\"" + BOOK + "\",\"author\":{\"name\":\"x\"}}",
        rules(Map.of("author", Map.of("country", "NL"))));
    sent("UPDATE \"authors\"")
        .forEach(sql -> assertTrue(sql.contains("\"country_code\" = "), sql));
  }

  @Test
  void takesNoHiddenFieldOfARelatedRow() {
    RequestException refused =
        assertThrows(
            RequestException.class,
            () ->
                patch(
                    "Author",
                    "{\"id\":1,\"books\":{\"$insert\":[{\"title\":\"x\",\"stock\":1}]}}",
                    rules(Map.of(), "books.stock")));
    assertEquals("Unknown field \"books.stock\"", refused.getMessage());
    assertEquals(List.of(), sent);
  }
}
