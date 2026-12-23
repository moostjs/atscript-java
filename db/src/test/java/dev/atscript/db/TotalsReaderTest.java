package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Requests for totals against the answers of the TypeScript controller, and the SQL it sent for
 * them. With a {@code database.url}, against its answers from that database.
 */
class TotalsReaderTest {
  private static final Path DIR =
      Path.of(System.getProperty("tables.dir", "../conformance/golden/tables"));
  private static final Pattern MARK = Pattern.compile("\\$(\\d+)");
  private static final Pattern SOME = Pattern.compile("\\$(?:limit|skip)=");

  /** Gives the rows the other server got, and remembers the statement. */
  static final class Recorder implements Database {
    @Override
    public FieldCipher cipher() {
      return TableReaderTest.CIPHER;
    }

    Sql sent;
    List<?> rows = List.of();

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      sent = sql;
      return rows.stream()
          .map(
              row ->
                  columns.stream().map(c -> Values.object(row).get(c.name())).toArray())
          .toList();
    }

    @Override
    public long count(Sql sql) {
      sent = sql;
      Map<String, Object> row = Values.object(rows.get(0));
      return ((Number) row.values().iterator().next()).longValue();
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
  void answersAsTheTypeScriptServer() throws Exception {
    compare(DIR, TableReaderTest.live(), 200);
  }

  @Test
  void answersAsItDoesFromSqlite() throws Exception {
    compare(SqliteTables.DIR, SqliteTables.open(), 200);
  }

  private static void compare(Path dir, Database live, int least) throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    Map<String, Object> golden =
        Values.object(AtJson.parse(Files.readString(dir.resolve("totals.json"))));
    List<?> bodies = (List<?>) golden.get("bodies");
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    for (Map.Entry<String, Object> entry : Values.object(golden.get("tables")).entrySet()) {
      String[] name = entry.getKey().split("#");
      Recorder recorder = new Recorder();
      AtTable table = AtTable.of(graph.type(name[0], name[1]));
      // (no order is a total one there)
      if (live != null && table.unique().isEmpty()) {
        continue;
      }
      TableReader reader =
          new TableReader(
              table,
              live == null ? recorder : live,
              List.of(),
              () -> null,
              TableReaderTest.host(table), null, null);
      for (Object raw : (List<?>) entry.getValue()) {
        List<?> answer = (List<?>) raw;
        String request = (String) answer.get(0);
        recorder.sent = null;
        recorder.rows = (List<?>) answer.get(4);
        // (groups the query does not order fully come in any order)
        boolean anyOrder = live != null;
        String expected =
            answer.get(1) + " "
                + sorted((String) bodies.get(((Number) answer.get(2)).intValue()), anyOrder);
        String raws = expected;
        String got;
        try {
          got = TableReaderTest.answer(reader, request);
        } catch (DatabaseException e) {
          got = "500 null";
          expected = expected.startsWith("500") ? got : expected;
        }
        got = got.substring(0, 4) + sorted(got.substring(4), anyOrder);
        String asked = live == null ? sql((List<?>) answer.get(3), reader.table()) : "";
        String did =
            live != null || recorder.sent == null
                ? ""
                : recorder.sent.text() + " " + AtJson.write(recorder.sent.params());
        requests++;
        if (live != null && SOME.matcher(request).find()
            && got.startsWith("200 [") && expected.startsWith("200 [")) {
          // (which of them a part has is left to the database too)
          expected = expected.substring(0, 4) + rows(expected);
          got = got.substring(0, 4) + rows(got);
        }
        if (live instanceof MongoDatabase) {
          if (expected.startsWith("200 [{") && got.startsWith("200 [{")) {
            expected = asked(expected, got);
          } else if (betterOnMongo(raws, got)) {
            continue;
          }
        }
        if (refusedOnPurpose(request, expected, got)) {
          continue;
        }
        if (!expected.equals(got) || !asked.equals(did)) {
          wrong.add(
              entry.getKey() + " " + request + "\n  expected " + expected + "\n  " + asked
                  + "\n  got      " + got + "\n  " + did);
        }
      }
    }
    System.out.println(requests + " requests for totals, " + wrong.size() + " differences");
    if (dir.equals(DIR) && System.getProperty("tables.report") != null) {
      Files.write(Path.of(System.getProperty("tables.report") + ".totals"), wrong);
    }
    assertTrue(requests > least);
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  /**
   * Values a column cannot have are refused in the conditions of the outer of two levels too; there
   * the other server checks patterns only, and leaves the rest to the database. It looks for a search
   * index only when it needs it, and then fails.
   */
  private static boolean refusedOnPurpose(String request, String expected, String got) {
    return got.startsWith("400")
        && (got.contains("Search index ") && expected.startsWith("500")
            // (MySQL: a time past its calendar, in words of its own)
            || expected.contains("Invalid date or time") && got.contains("Invalid date or time")
            || got.contains("Invalid filter value for ")
                && request.contains("$from=")
                && !expected.startsWith("500"));
  }

  /** What the TypeScript server fails at on MongoDB. */
  private static boolean betterOnMongo(String expected, String got) {
    return expected.startsWith("500")
        && (got.startsWith("500")
            || expected.contains("cannot contain '.'")
            || expected.contains("can't $divide by zero") && got.startsWith("200"));
  }

  /** The rows without the groups nobody selected: MongoDB is the only one to give those. */
  private static String asked(String expected, String got) {
    Set<String> known = new HashSet<>();
    ((List<?>) AtJson.parse(got.substring(4))).forEach(row -> paths(row, "", known));
    List<?> rows = (List<?>) AtJson.parse(expected.substring(4));
    rows.forEach(row -> keep(row, "", known));
    return expected.substring(0, 4)
        + rows.stream().map(Values::canonical).sorted().toList();
  }

  private static void paths(Object value, String at, Set<String> out) {
    if (value instanceof Map<?, ?> object) {
      object.forEach(
          (name, item) -> {
            out.add(at + name);
            paths(item, at + name + ".", out);
          });
    }
  }

  private static void keep(Object value, String at, Set<String> known) {
    if (value instanceof Map<?, ?> object) {
      object.keySet().removeIf(name -> !known.contains(at + name));
      object.forEach((name, item) -> keep(item, at + name + ".", known));
    }
  }

  private static int rows(String answer) {
    return ((List<?>) AtJson.parse(answer.substring(4))).size();
  }

  /** The statement with a parameter for each mark, in the order of the marks. */
  private static String sql(List<?> statements, AtTable table) {
    if (statements.isEmpty()) {
      return "";
    }
    List<?> statement = (List<?>) statements.get(statements.size() - 1);
    String text = (String) statement.get(0);
    // (all rows are one group: that is known without the database)
    if (text.equals("SELECT 1 AS \"count\"")) {
      return "";
    }
    List<?> params = (List<?>) statement.get(1);
    List<Object> out = new ArrayList<>();
    MARK.matcher(text)
        .results()
        .forEach(m -> out.add(params.get(Integer.parseInt(m.group(1)) - 1)));
    String all =
        String.join(", ", table.columns().values().stream().map(c -> Sql.quote(c.name())).toList());
    return MARK.matcher(text).replaceAll("?").replace("SELECT * FROM", "SELECT " + all + " FROM")
        + " " + AtJson.write(out);
  }

  private static String sorted(String body, boolean anyOrder) {
    Object value = AtJson.parse(body);
    return anyOrder && value instanceof List<?> rows
        ? rows.stream().map(Values::canonical).sorted().toList().toString()
        : Values.canonical(value);
  }

  /** A field the rules hide is answered like one that does not exist, wherever a query names it. */
  @Test
  void hidesFields() throws Exception {
    AtTable table = sales();
    TableReader reader = new TableReader(table, new Recorder());
    for (String field : List.of("amount", "region", "soldAt", "details.kind")) {
      ReadRules rules =
          new ReadRules() {
            @Override
            public boolean visible(String path) {
              return !path.equals(field);
            }
          };
      for (String query :
          List.of(
              "$groupBy=%s",
              "$select=sum(%s)",
              "$select=countDistinct(paid,%s)",
              "$select=sum(quantity*%s):n",
              "$select=count(*|%s!=null):n",
              "$select=first(paid)&$rowOrder=%s",
              "$select=bucket(%s,day):d,count(*)&$groupBy=d",
              "$select=paid,count(*)&$groupBy=paid&$sort=%s",
              "$select=paid,count(*)&$groupBy=paid&$having=%s=1",
              "%s=1&$groupBy=paid",
              "$from=($select=paid,max(%s):n&$groupBy=paid)&$select=sum(n)",
              "$from=($select=%s&$groupBy=%s)&$select=count(*)",
              "$from=($select=paid,count(*):n&$groupBy=paid)&$select=max(%s)")) {
        String hidden = refused(reader, query.replace("%s", field), rules);
        String missing = refused(reader, query.replace("%s", "nope"), ReadRules.ALL);
        assertEquals(missing, hidden.replace(field, "nope"), query + " " + field);
      }
    }
  }

  private static String refused(TableReader reader, String query, ReadRules rules) {
    return AtJson.write(
        assertThrows(RequestException.class, () -> reader.query(query, rules), query).body());
  }

  /** Rows outside of the scope are in no total. */
  @Test
  void keepsToTheScope() throws Exception {
    Recorder recorder = new Recorder();
    recorder.rows = List.of(Map.of("n", 1));
    TableReader reader = new TableReader(sales(), recorder);
    ReadRules rules =
        new ReadRules() {
          @Override
          public Map<String, Object> scope() {
            return Map.of("region", "n");
          }
        };
    for (String query :
        List.of(
            "$select=count(*):n",
            "$groupBy=paid&$count",
            "quantity>1^quantity<0&$groupBy=paid",
            "$select=first(paid):n&$rowOrder=region",
            "$select=count(*|paid=true):n",
            "$from=($groupBy=paid)&$select=count(*):n",
            "$from=($groupBy=paid)&$count")) {
      reader.query(query, rules);
      String sent = recorder.sent.text();
      String from = "FROM \"sales\" WHERE ";
      assertEquals(2, sent.split(java.util.regex.Pattern.quote(from), -1).length, sent);
      String where = sent.substring(sent.indexOf(from) + from.length());
      assertTrue(where.matches("(\\(.*?\\) AND )?\"region\" = \\?.*"), sent);
      assertTrue(recorder.sent.params().contains("n"), sent);
    }
  }

  private static AtTable sales() throws Exception {
    AtGraph graph =
        AtGraph.parse(Files.readString(Path.of("../conformance/golden/tables/graph.json")));
    return AtTable.of(graph.type("sales.as", "Sale"));
  }
}
