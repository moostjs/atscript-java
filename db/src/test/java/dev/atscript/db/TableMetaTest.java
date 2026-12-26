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
  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    compare(DIR);
  }

  @Test
  void answersAsItDoesForSqlite() throws Exception {
    compare(SqliteTables.DIR);
  }

  private static void compare(Path dir) throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(dir.resolve("meta.json"))));
    Map<String, String> paths = new HashMap<>();
    golden.values().forEach(
        answer -> paths.put((String) object(answer).get("id"), (String) object(answer).get("path")));
    List<String> wrong = new ArrayList<>();
    Database live = TableReaderTest.live();
    for (Map.Entry<String, Object> entry : golden.entrySet()) {
      String[] name = entry.getKey().split("#");
      Map<String, Object> answer = object(entry.getValue());
      Map<String, Object> expected = object(AtJson.parse((String) answer.get("body")));
      AtTable table = AtTable.of(graph.type(name[0], name[1]));
      Map<String, Object> got =
          TableMeta.readByPost(
              TableMeta.of(
                  table,
                  (String) answer.get("path"),
                  ReadRules.ALL,
                  Set.of(),
                  List.of(),
                  paths::get,
                  table.dialect().vectors(live) ? Meanings.COMPARED : Meanings.UNCOMPARED));
      reduce(expected);
      for (String key : List.of("primaryKeys", "preferredId", "relations", "fields", "type", "crud",
          "versionColumn", "nullsPlacement", "actions", "searchable", "vectorSearchable", "geoSearchable", "searchIndexes", "bucketUnits",
          "aggregateFns", "aggregateExpressions", "conditionalAggregates", "distinctFieldLists",
          "nestedAggregates", "readsByPost")) {
        String want = Values.canonical(expected.get(key));
        String have = Values.canonical(got.get(key));
        // (MySQL before 9, SQL Server 2022: the other side says so until it has asked the database)
        if (Set.of(MysqlDialect.INSTANCE, MssqlDialect.INSTANCE).contains(table.dialect())
            && Set.of("vectorSearchable", "searchIndexes").contains(key)
            && got.get("vectorSearchable").equals(false)) {
          continue;
        }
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
    Map<String, Object> crud = object(meta.get("crud"));
    crud.keySet().retainAll(Set.of("query", "pages", "one", "geo"));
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
