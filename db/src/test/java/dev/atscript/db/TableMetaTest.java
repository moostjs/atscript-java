package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
import org.junit.jupiter.api.Test;

/** {@code /meta} against the answers of the TypeScript controller for the same models. */
class TableMetaTest {
  private static final Path DIR =
      Path.of(System.getProperty("tables.dir", "../conformance/golden/tables"));

  /** What the TypeScript server does and this one does not, so does not claim either. */
  private static final Set<String> LATER_FIELD_FLAGS =
      Set.of("geo", "derived", "computed", "readOnly");

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(DIR.resolve("meta.json"))));
    Map<String, String> paths = new HashMap<>();
    golden.values().forEach(
        answer -> paths.put((String) object(answer).get("id"), (String) object(answer).get("path")));
    List<String> wrong = new ArrayList<>();
    for (Map.Entry<String, Object> entry : golden.entrySet()) {
      String[] name = entry.getKey().split("#");
      Map<String, Object> answer = object(entry.getValue());
      Map<String, Object> expected = object(AtJson.parse((String) answer.get("body")));
      Map<String, Object> got =
          TableMeta.of(
              AtTable.of(graph.type(name[0], name[1])),
              (String) answer.get("path"),
              ReadRules.ALL,
              Set.of(),
              List.of(),
              paths::get);
      reduce(expected);
      for (String key : List.of("primaryKeys", "preferredId", "relations", "fields", "type", "crud",
          "versionColumn", "nullsPlacement", "actions", "searchable", "searchIndexes", "bucketUnits",
          "aggregateFns", "aggregateExpressions", "conditionalAggregates", "distinctFieldLists",
          "nestedAggregates")) {
        String want = Values.canonical(expected.get(key));
        String have = Values.canonical(got.get(key));
        if (!want.equals(have)) {
          wrong.add(entry.getKey() + " " + key + "\n  expected " + clip(want, have) + "\n  got      "
              + clip(have, want));
        }
      }
      // (the same keys in the same order, less those of features to come)
      assertEquals(expected.keySet().toString(), got.keySet().toString(), entry.getKey());
    }
    assertTrue(golden.size() > 2);
    System.out.println(golden.size() + " tables, " + wrong.size() + " differences");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(6, wrong.size()))));
  }

  private static void reduce(Map<String, Object> meta) {
    Map<String, Object> fields = object(meta.get("fields"));
    fields.values().removeIf(field -> object(field).containsKey("hostComputed"));
    for (Object raw : fields.values()) {
      Map<String, Object> field = object(raw);
      field.keySet().removeAll(LATER_FIELD_FLAGS);
      if (field.containsKey("filterOps")) {
        list(field.get("filterOps")).remove("$geoWithin");
      }
    }
    list(meta.get("searchIndexes")).removeIf(index -> "vector".equals(object(index).get("type")));
    Map<String, Object> crud = object(meta.get("crud"));
    crud.keySet().retainAll(Set.of("query", "pages", "one"));
    list(crud.get("query")).retainAll(TableMeta.QUERY_CONTROLS);
    list(crud.get("pages")).retainAll(TableMeta.PAGES_CONTROLS);
    list(crud.get("one")).retainAll(TableMeta.ONE_CONTROLS);
  }

  /** The part of a long text around where it stops matching. */
  private static String clip(String text, String other) {
    int at = 0;
    while (at < text.length() && at < other.length() && text.charAt(at) == other.charAt(at)) {
      at++;
    }
    return "…" + text.substring(Math.max(0, at - 120), Math.min(text.length(), at + 160));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object raw) {
    return (List<Object>) raw;
  }
}
