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
import org.junit.jupiter.api.Test;

/** What rules do to a search by meaning, and what a server without a model answers. */
class VectorSearchTest {
  private final TotalsReaderTest.Recorder recorder = new TotalsReaderTest.Recorder();
  private final List<String> embedded = new ArrayList<>();

  private static AtTable memos() throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    return AtTable.of(AtGraph.parse(Files.readString(graph)).type("memos.as", "Memo"));
  }

  private TableReader reader() throws Exception {
    return new TableReader(
        memos(),
        recorder,
        List.of(),
        () ->
            (text, table, index) -> {
              embedded.add(text + " " + index);
              return new double[] {1, 0.5, 0};
            },
        null, null, null);
  }

  private static ReadRules rules(String hidden, Map<String, Object> scope) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return !path.equals(hidden);
      }

      @Override
      public Map<String, Object> scope() {
        return scope;
      }
    };
  }

  private static RequestException refused(TableReader reader, String query, ReadRules rules) {
    return assertThrows(RequestException.class, () -> reader.query(query, rules), query);
  }

  /** What is near to a text would tell the meaning of a hidden field. */
  @Test
  void hidesIndexes() throws Exception {
    TableReader reader = reader();
    ReadRules noMeaning = rules("meaning", null);
    String missing =
        AtJson.write(refused(reader, "$search=dry&$vector=nope", ReadRules.ALL).body());
    assertEquals(
        missing.replace("nope", "meaning"),
        AtJson.write(refused(reader, "$search=dry&$vector=meaning", noMeaning).body()));
    assertEquals(
        "No vector index available",
        refused(reader, "$search=dry&$vector=", noMeaning).getMessage());
    assertEquals(null, recorder.sent);
    assertEquals(List.of(), embedded);
    assertEquals(List.of(), reader.query("$search=dry&$vector=mood", noMeaning));
    assertEquals(List.of("dry mood"), embedded);

    Map<String, Object> meta =
        TableMeta.of(memos(), "/memos", noMeaning, Set.of(), List.of(), id -> null, Meanings.COMPARED);
    assertFalse(AtJson.write(meta).contains("\"meaning\""));
    assertTrue(AtJson.write(meta).contains("\"mood\""));
  }

  @Test
  void keepsToTheScope() throws Exception {
    reader().query("$search=dry&$vector=meaning", rules(null, Map.of("stars", 5)));
    assertTrue(recorder.sent.text().contains("WHERE \"stars\" = ?"), recorder.sent.text());
    assertEquals(List.of("[1,0.5,0]", 5, 1000L), recorder.sent.params());
  }

  /** A model that gives another number of values than the field holds. */
  @Test
  void refusesAVectorOfAnotherLength() throws Exception {
    TableReader reader =
        new TableReader(
            memos(), recorder, List.of(), () -> (text, table, index) -> new double[] {1, 0.5}, null,
            null, null);
    RequestException refused = refused(reader, "$search=dry&$vector=meaning", ReadRules.ALL);
    assertEquals(400, refused.status());
    assertEquals("The vector index \"meaning\" takes 3 numbers, got 2", refused.getMessage());
    assertEquals(null, recorder.sent);
  }

  @Test
  void needsAnEmbedding() throws Exception {
    TableReader reader = new TableReader(memos(), recorder);
    RequestException refused = refused(reader, "$search=dry&$vector=", ReadRules.ALL);
    assertEquals(501, refused.status());
    assertEquals(null, recorder.sent);
    Map<String, Object> meta = TableMeta.of(memos(), "/memos", ReadRules.ALL);
    assertEquals(false, meta.get("vectorSearchable"));
    assertFalse(AtJson.write(meta).contains("\"type\":\"vector\""));
  }
}
