package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * The parts of a search that need no database, against those of the TypeScript server; and what a
 * search finds where a request may not see every field.
 */
class SearchTest {
  private static List<?> golden(String name) throws Exception {
    List<?> out =
        (List<?>)
            Values.object(
                    AtJson.parse(Files.readString(Path.of("../conformance/golden/search.json"))))
                .get(name);
    assertTrue(out.size() > 100);
    return out;
  }

  @Test
  void cutsExcerpts() throws Exception {
    for (Object raw : golden("excerpts")) {
      List<?> entry = (List<?>) raw;
      String text = (String) entry.get(0);
      assertEquals(
          AtJson.write(entry.get(2)),
          AtJson.write(Snippet.of(text, ((Number) entry.get(1)).intValue())),
          () -> AtJson.write(entry));
    }
  }

  @Test
  void readsTerms() throws Exception {
    for (Object raw : golden("terms")) {
      List<?> entry = (List<?>) raw;
      assertEquals(entry.get(1), SearchTerm.groups((String) entry.get(0)), () -> AtJson.write(entry));
    }
  }

  @Test
  void findsNumbers() throws Exception {
    for (Object raw : golden("ranges")) {
      List<?> entry = (List<?>) raw;
      String term = (String) entry.get(0);
      SearchTerm.Range bounds = SearchIndex.bounds(entry.get(1));
      Long exact = SearchTerm.integer(term);
      List<SearchTerm.Range> found =
          bounds != null
              ? SearchTerm.startingWith(term, bounds)
              : exact == null ? List.of() : List.of(new SearchTerm.Range(exact, exact));
      assertEquals(
          AtJson.write(entry.get(2)),
          AtJson.write(found.stream().map(range -> List.of(range.from(), range.to())).toList()),
          () -> AtJson.write(entry));
    }
  }

  private final TableActionsTest.Rows rows = new TableActionsTest.Rows(List.of());

  private static AtTable table(String name) throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    return AtTable.of(AtGraph.parse(Files.readString(graph)).type("search.as", name));
  }

  private static ReadRules without(String hidden) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return !path.equals(hidden);
      }
    };
  }

  private String refused(TableReader reader, String query, ReadRules rules) {
    rows.statements.clear();
    String message =
        (String)
            assertThrows(RequestException.class, () -> reader.query(query, rules))
                .body()
                .get("message");
    assertEquals(List.of(), rows.statements);
    return message;
  }

  /** What an index finds would tell what is in a hidden field: it is as if there were none. */
  @Test
  void hidesAnIndexWithAHiddenField() throws Exception {
    TableReader reader = new TableReader(table("Article"), rows);
    for (String hidden : List.of("intro", "refNo")) {
      ReadRules rules = without(hidden);
      assertEquals("No search index available", refused(reader, "$search=dry", rules));
      assertEquals("Search index \"main\" not found", refused(reader, "$search=dry&$index=main", rules));
      assertEquals(
          "Search index \"atscript__fulltext__main\" not found",
          refused(reader, "$search=dry&$index=atscript__fulltext__main", rules));
      assertEquals(
          "Unknown field \"" + hidden + "\"",
          refused(reader, "$search=dry&$index=notes&$snippet=" + hidden, rules));
      reader.query("$search=dry&$index=notes&$snippet=about.note", rules);
      assertEquals(1, rows.statements.size());
      Map<String, Object> meta = TableMeta.of(reader.table(), "/articles", rules);
      assertEquals(false, meta.get("searchable"));
      assertEquals(
          List.of("numbers", "notes", "summary"),
          ((List<?>) meta.get("searchIndexes"))
              .stream().map(index -> Values.object(index).get("name")).toList());
      assertTrue(controls(meta).containsAll(Set.of("search", "index", "rank", "snippet")));
    }
  }

  @Test
  void looksThroughVisibleFieldsOnly() throws Exception {
    TableReader reader = new TableReader(table("Badge"), rows);
    assertEquals(List.of(), reader.query("$search=1", ReadRules.ALL));
    assertTrue(rows.statements.toString().contains("\"id\""), rows.statements.toString());
    ReadRules rules = without("id");
    rows.statements.clear();
    reader.query("$search=1", rules);
    assertTrue(rows.statements.toString().contains("WHERE 1=1"), rows.statements.toString());
    Map<String, Object> meta = TableMeta.of(reader.table(), "/badges", rules);
    assertEquals(false, meta.get("searchable"));
    assertEquals(
        Set.of(), Set.copyOf(controls(meta).stream().filter(Set.of("search", "rank")::contains).toList()));
  }

  private static List<?> controls(Map<String, Object> meta) {
    return (List<?>) Values.object(meta.get("crud")).get("query");
  }
}
