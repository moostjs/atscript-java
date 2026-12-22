package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * Read requests against the answers of the TypeScript controller, and the SQL it sent for them. With
 * a {@code database.url}, against its answers from that database.
 */
class TableReaderTest {
  private static final Path DIR =
      Path.of(System.getProperty("tables.dir", "../conformance/golden/tables"));
  private static final int COUNT = 57;

  static Database live() {
    String url = System.getProperty("database.url");
    if (url == null) {
      return null;
    }
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(url);
    return new JdbcDatabase(new HikariDataSource(config));
  }

  /** Answers with prepared rows and remembers the statements. */
  private static final class Recorder implements Database {
    final List<Object> statements = new ArrayList<>();
    List<?> rows = List.of();

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      statements.add(List.of(sql.text(), sql.params()));
      long limit = ((Number) sql.params().get(sql.params().size() - (offset(sql) ? 2 : 1))).longValue();
      return rows.stream()
          .limit(limit)
          .map(row -> columns.stream().map(c -> object(row).get(c.name())).toArray())
          .toList();
    }

    private static boolean offset(Sql sql) {
      return sql.text().endsWith(" OFFSET ?");
    }

    @Override
    public long count(Sql sql) {
      statements.add(List.of(sql.text(), sql.params()));
      return COUNT;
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
  }

  @Test
  void refusesAnIdThatCannotBeRead() throws Exception {
    Path shop = Path.of("../conformance/golden/tables/graph.json");
    Map<String, Object> graph = object(AtJson.parse(Files.readString(shop)));
    Map<String, Object> tables = object(graph.get("tables"));
    String name = "shop.as#Coupon";
    Map<String, Object> table = object(tables.get(name));
    String id = (String) ((List<?>) table.get("preferredId")).get(0);
    for (Object column : (List<?>) table.get("columns")) {
      if (id.equals(object(column).get("path"))) {
        object(column).put("writeOnly", true);
      }
    }
    AtTable sealed = AtTable.of(AtGraph.parse(AtJson.write(graph)).type("shop.as", "Coupon"));
    IllegalArgumentException refused =
        assertThrows(IllegalArgumentException.class, () -> new TableReader(sealed, new Recorder()));
    assertTrue(refused.getMessage().contains("cannot be @db.writeOnly"), refused.getMessage());
  }

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(DIR.resolve("reads.json"))));
    List<?> bodies = (List<?>) golden.get("bodies");
    List<String> wrong = new ArrayList<>();
    Database live = live();
    int requests = 0;
    int intended = 0;
    for (Map.Entry<String, Object> entry : object(golden.get("tables")).entrySet()) {
      String[] name = entry.getKey().split("#");
      Recorder database = new Recorder();
      AtTable table = AtTable.of(graph.type(name[0], name[1]));
      TableReader reader = new TableReader(table, live == null ? database : live);
      for (Object raw : (List<?>) object(entry.getValue()).get("answers")) {
        List<?> answer = (List<?>) raw;
        String request = (String) answer.get(0);
        database.statements.clear();
        database.rows =
            ((Number) answer.get(1)).intValue() == 0
                ? List.of()
                : (List<?>) object(entry.getValue()).get("rows");
        String got = answer(reader, request);
        String body = (String) bodies.get(((Number) answer.get(4)).intValue());
        if (differsOnPurpose(body, got)) {
          intended++;
          continue;
        }
        // (rows nobody asked an order for come in any)
        boolean anyOrder = live != null && request.startsWith("query") && !request.contains("$sort");
        String expected =
            sorted(answer.get(2) + " " + body, anyOrder)
                + "\n  "
                + (live != null
                    ? "[]"
                    : sql(table, (List<?>) answer.get(5), database.statements.size()));
        requests++;
        got = sorted(got, anyOrder);
        if (!expected.equals(got + "\n  " + AtJson.write(database.statements))) {
          wrong.add(
              entry.getKey() + " " + request + "\n  expected " + expected + "\n  got      " + got
                  + "\n  " + AtJson.write(database.statements));
        }
      }
    }
    assertTrue(requests > 1000);
    System.out.println(
        requests + " requests, " + wrong.size() + " differences, " + intended + " intended");
    if (System.getProperty("tables.report") != null) {
      Files.write(Path.of(System.getProperty("tables.report")), wrong);
    }
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  /**
   * The statements of the TypeScript server, with the marks of JDBC and all columns by name. It
   * counts the rows of every page, also of one that is not full and so tells their number, or that
   * is refused.
   */
  private static String sql(AtTable table, List<?> statements, int sent) {
    String all =
        String.join(
            ", ", table.columns().values().stream().map(c -> Sql.quote(c.name())).toList());
    List<Object> out = new ArrayList<>();
    int last = statements.size() - 1;
    boolean spared =
        last >= 0
            && sent == last
            && ((String) ((List<?>) statements.get(last)).get(0)).startsWith("SELECT COUNT(*)");
    for (Object statement : spared ? statements.subList(0, last) : statements) {
      List<?> parts = (List<?>) statement;
      String text = ((String) parts.get(0)).replaceAll("\\$\\d+", "?");
      out.add(List.of(text.replace("SELECT * FROM", "SELECT " + all + " FROM"), parts.get(1)));
    }
    return AtJson.write(out);
  }

  /**
   * Where this server answers otherwise and should: it names no relations or distances to filter by,
   * as it has none yet.
   */
  private static boolean differsOnPurpose(String expected, String got) {
    return expected.contains("\"code\":\"NAVIGATION_PATH\"")
            && got.contains("\"code\":\"NAVIGATION_PATH\"")
        || expected.replace(", $geoWithin)", ")").equals(got.substring(got.indexOf(' ') + 1))
            && expected.contains("$geoWithin");
  }

  /** An answer with the keys of its objects in order: the order means nothing to a client. */
  private static String sorted(String answer, boolean rowsToo) {
    int at = answer.indexOf(' ') + 1;
    Object body = sorted(AtJson.parse(answer.substring(at)));
    if (rowsToo && body instanceof List<?> rows) {
      body = rows.stream().map(AtJson::write).sorted().toList();
    }
    return answer.substring(0, at) + AtJson.write(body);
  }

  private static Object sorted(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(TableReaderTest::sorted).toList();
    }
    if (value instanceof Map<?, ?>) {
      Map<String, Object> out = new TreeMap<>();
      object(value).forEach((key, item) -> out.put(key, sorted(item)));
      return out;
    }
    return value;
  }

  private static String answer(TableReader reader, String request) {
    int mark = request.indexOf('?');
    String path = mark < 0 ? request : request.substring(0, mark);
    String query = mark < 0 ? null : request.substring(mark + 1);
    try {
      Object body =
          switch (path) {
            case "query" -> reader.query(query, ReadRules.ALL);
            case "pages" -> reader.pages(query, ReadRules.ALL);
            case "one" -> reader.one(query, ReadRules.ALL);
            default ->
                reader.one(
                    URLDecoder.decode(
                        path.substring("one/".length()).replace("+", "%2B"),
                        StandardCharsets.UTF_8),
                    query,
                    ReadRules.ALL);
          };
      return "200 " + AtJson.write(body);
    } catch (RequestException e) {
      return e.status() + " " + AtJson.write(e.body());
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
