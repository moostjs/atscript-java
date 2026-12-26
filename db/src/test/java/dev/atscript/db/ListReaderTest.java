package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ListReaderTest {
  private static final Map<String, Object> GOLDEN = golden();
  private static final Map<String, AtNode> TYPES =
      AtGraph.parse(AtJson.write(GOLDEN.get("graph"))).files().get("values.as");

  private static Map<String, Object> golden() {
    try {
      return Values.object(
          AtJson.parse(Files.readString(Path.of("../conformance/golden/lists.json"))));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static List<AtModel> models(Object rows) {
    List<AtModel> out = new ArrayList<>();
    for (Object row : (List<?>) rows) {
      out.add(() -> Values.object(row));
    }
    return out;
  }

  private static String answer(ListReader reader, String name, String request, ReadRules rules) {
    int mark = request.indexOf('?');
    String path = mark < 0 ? request : request.substring(0, mark);
    String query = mark < 0 ? null : request.substring(mark + 1);
    try {
      Object body =
          switch (path) {
            case "meta" -> TableMeta.readByPost(reader.meta("/" + name, rules, type -> null));
            case "query" -> reader.query(query, rules);
            case "pages" -> reader.pages(query, rules);
            case "one" -> reader.one(parameters(query)::get, rules);
            default -> reader.one(decoded(path.substring("one/".length())), rules);
          };
      return "200 " + Values.canonical(body);
    } catch (RequestException e) {
      return e.status() + " " + Values.canonical(e.body());
    }
  }

  private static String decoded(String text) {
    return URLDecoder.decode(text, StandardCharsets.UTF_8);
  }

  private static Map<String, String> parameters(String query) {
    Map<String, String> out = new HashMap<>();
    for (String part : query == null ? new String[0] : query.split("&")) {
      String[] pair = part.split("=", 2);
      out.put(decoded(pair[0]), decoded(pair[1]));
    }
    return out;
  }

  @Test
  void answersAsTheTypeScriptServer() {
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    for (Map.Entry<String, Object> list : Values.object(GOLDEN.get("lists")).entrySet()) {
      Map<String, Object> recorded = Values.object(list.getValue());
      ListReader reader = new ListReader(TYPES.get(list.getKey()), models(recorded.get("rows")));
      for (Object raw : (List<?>) recorded.get("answers")) {
        List<?> answer = (List<?>) raw;
        String request = (String) answer.get(0);
        String expected =
            answer.get(1) + " " + Values.canonical(AtJson.parse((String) answer.get(2)));
        String got = answer(reader, list.getKey(), request, ReadRules.ALL);
        requests++;
        if (!expected.equals(got)) {
          wrong.add(list.getKey() + " " + request + "\n  expected " + expected + "\n  got      " + got);
        }
      }
    }
    assertTrue(requests > 3000);
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(8, wrong.size()))), wrong.size() + " wrong");
  }

  // ── Rules ─────────────────────────────────────────────────────────────────

  private static ListReader levels() {
    return new ListReader(
        TYPES.get("Level"),
        models(
            List.of(
                Map.of("id", 1L, "name", "Low", "group", "x"),
                Map.of("id", 2L, "name", "High", "group", "y"))));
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

  @Test
  void hidesFields() {
    ReadRules rules = rules("group", null);
    assertEquals(
        List.of(Map.of("id", 1L, "name", "Low"), Map.of("id", 2L, "name", "High")),
        levels().query(null, rules));
    assertEquals(Map.of("id", 1L, "name", "Low"), levels().one("1", rules));
    for (String query : List.of("group=x", "$sort=group", "$select=group", "$select=-group")) {
      assertEquals(
          "Unknown field \"group\"",
          assertThrows(RequestException.class, () -> levels().query(query, rules)).getMessage(),
          query);
    }
    assertFalse(AtJson.write(levels().meta("/levels", rules, type -> null)).contains("group\":"));
    assertEquals(List.of(), levels().query("$search=low", rules("name", null)));
  }

  @Test
  void hidesRows() {
    ReadRules rules = rules("", Map.of("group", "y"));
    assertEquals(1, levels().query(null, rules).size());
    assertEquals(List.of(), levels().query("group=x", rules));
    assertEquals(1L, levels().pages(null, rules).get("count"));
    assertEquals("High", levels().one("2", rules).get("name"));
    assertEquals(404, assertThrows(RequestException.class, () -> levels().one("1", rules)).status());
  }

  @Test
  void refusesRowsWithTheSameKey() {
    List<AtModel> twice = models(List.of(Map.of("id", 1L), Map.of("id", 1L)));
    assertEquals(
        "Two rows of Level have the id 1",
        assertThrows(
                IllegalArgumentException.class, () -> new ListReader(TYPES.get("Level"), twice))
            .getMessage());
  }
}
