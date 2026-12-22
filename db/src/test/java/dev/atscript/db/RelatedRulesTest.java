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
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** What rules hide of related rows. The author 1 wrote the book {@code b}. */
class RelatedRulesTest {
  private final List<Sql> sent = new ArrayList<>();

  private final Database database =
      new Database() {
        @Override
        public List<Object[]> select(Sql sql, List<AtColumn> columns) {
          sent.add(sql);
          return List.<Object[]>of(columns.stream().map(this::cell).toArray());
        }

        private Object cell(AtColumn column) {
          return switch (column.path()) {
            case "id" -> column.design().equals("number") ? (Object) 1L : "b";
            case "authorId", "mentorId", "editorId" -> 1L;
            default -> null;
          };
        }

        @Override
        public long count(Sql sql) {
          throw new UnsupportedOperationException();
        }

        @Override
        public long update(Sql sql) {
          throw new UnsupportedOperationException();
        }

        @Override
        public <T> T transaction(Supplier<T> work) {
          throw new UnsupportedOperationException();
        }

        @Override
        public String columnType(AtTable table, AtColumn column) {
          throw new UnsupportedOperationException();
        }
      };

  private static final class Hidden implements ReadRules {
    final List<String> paths;
    final Map<String, Map<String, Object>> scopes;

    Hidden(List<String> paths, Map<String, Map<String, Object>> scopes) {
      this.paths = paths;
      this.scopes = scopes;
    }

    @Override
    public boolean visible(String path) {
      return !paths.contains(path);
    }

    @Override
    public Map<String, Object> scope(String relation) {
      return scopes.get(relation);
    }
  }

  private static AtTable authors() throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    return AtTable.of(AtGraph.parse(Files.readString(graph)).type("library.as", "Author"));
  }

  private String query(String query, List<String> hidden) throws Exception {
    return query(query, hidden, Map.of());
  }

  private String query(
      String query, List<String> hidden, Map<String, Map<String, Object>> scopes)
      throws Exception {
    sent.clear();
    return AtJson.write(
        new TableReader(authors(), database).query(query, new Hidden(hidden, scopes)));
  }

  private void unknown(String field, String query, List<String> hidden) {
    RequestException refused =
        assertThrows(RequestException.class, () -> query(query, hidden));
    assertEquals("Unknown field \"" + field + "\"", refused.getMessage());
    assertTrue(sent.isEmpty());
  }

  @Test
  void leavesOutHiddenFieldsOfRelatedRows() throws Exception {
    String all = query("$with=books", List.of());
    String some = query("$with=books", List.of("books.stock", "stock"));
    assertTrue(all.contains("\"stock\""));
    assertFalse(some.contains("\"stock\""));
    assertFalse(sent.get(1).text().contains("on_stock"));
    // (the same name in the table itself is another field)
    assertTrue(query("$with=books", List.of("title")).contains("\"title\""));
  }

  @Test
  void joinsByHiddenKeysWithoutShowingThem() throws Exception {
    String rows = query("$with=books($select=title)&$select=name", List.of("id", "books.authorId"));
    assertEquals("[{\"name\":null,\"books\":[{\"title\":null}]}]", rows);
  }

  @Test
  void answersAsIfHiddenFieldsWereNotThere() {
    unknown("books.stock", "$with=books(stock=1)", List.of("books.stock"));
    unknown("books.stock", "$with=books($sort=stock)", List.of("books.stock"));
    unknown("books.stock", "$with=books($select=stock)", List.of("books.stock"));
    unknown("books.stock", "books=$some(stock=1)", List.of("books.stock"));
    unknown("books", "books=$some(stock=1)", List.of("books"));
    unknown("books", "books=$some()", List.of("books"));
    unknown("mentor.books.stock", "mentor=$some(books=$none(stock=1))", List.of("mentor.books.stock"));
    unknown("mentor.books.stock", "$with=mentor(books=$some(stock=1))", List.of("mentor.books.stock"));
    unknown("mentor.books.stock", "$with=mentor.books(stock=1)", List.of("mentor.books.stock"));
  }

  @Test
  void answersAsIfHiddenRelationsWereNotThere() {
    for (String query : List.of("$with=books", "$with=books.tags", "$with=books(stock=1)")) {
      RequestException refused =
          assertThrows(RequestException.class, () -> query(query, List.of("books")));
      assertEquals(
          "Unknown relation \"books\" in $with. Available relations: mentor, students, edited",
          refused.body().get("message"));
    }
    RequestException refused =
        assertThrows(
            RequestException.class, () -> query("$with=mentor.books", List.of("mentor.books")));
    assertEquals(
        "Unknown relation \"books\" in $with. Available relations: mentor, students, edited",
        refused.body().get("message"));
  }

  @Test
  void loadsOnlyRelatedRowsWithinTheirScope() throws Exception {
    Map<String, Map<String, Object>> scopes =
        Map.of("books", Map.of("stock", 5L), "mentor.books", Map.of("title", "mine"));
    query("$with=books(title=x),mentor.books", List.of(), scopes);
    assertEquals(4, sent.size());
    Sql books = sent.get(1);
    assertTrue(
        books.text().endsWith(
            "WHERE \"author_id\" = ANY(?) AND \"title\" = ?"
                + " AND \"on_stock\" = CAST(? AS BIGINT)"),
        books.text());
    assertEquals(List.of("x", 5L), books.params().subList(1, 3));
    assertEquals("mine", sent.get(3).params().get(1));
  }

  @Test
  void filtersOnlyByRelatedRowsWithinTheirScope() throws Exception {
    Map<String, Map<String, Object>> scopes =
        Map.of("books", Map.of("stock", 5L), "mentor.books", Map.of("title", "mine"));
    query("books=$none()", List.of(), scopes);
    assertTrue(
        sent.get(0).text().contains(
            "NOT EXISTS (SELECT 1 FROM \"library\".\"books\" AS \"_rf1\" WHERE"
                + " \"_rf1\".\"author_id\" = \"authors\".\"id\""
                + " AND \"_rf1\".\"on_stock\" = CAST(? AS BIGINT))"),
        sent.get(0).text());
    query("mentor=$some(books=$some(stock=1))", List.of(), scopes);
    assertEquals(List.of(1L, "mine"), sent.get(0).params().subList(0, 2));
    // (rows the client only filters by are not loaded, and those of $with have their own path)
    query("$with=mentor(books=$some(stock=1))", List.of(), scopes);
    assertEquals(List.of(1L, "mine"), sent.get(1).params().subList(1, 3));
  }

  @Test
  void describesOnlyVisibleRelations() throws Exception {
    Map<String, Object> meta =
        TableMeta.of(authors(), "/authors", new Hidden(List.of("books", "edited"), Map.of()));
    assertEquals(
        "[{\"name\":\"mentor\",\"direction\":\"to\",\"isArray\":false,\"filterable\":true},"
            + "{\"name\":\"students\",\"direction\":\"from\",\"isArray\":true,\"filterable\":true}]",
        AtJson.write(meta.get("relations")));
  }
}
