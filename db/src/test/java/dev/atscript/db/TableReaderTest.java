package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mongodb.ConnectionString;
import com.mongodb.MongoException;
import com.mongodb.client.MongoClients;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Read requests against the answers of the TypeScript controller, and the SQL it sent for them. With
 * a {@code LIVE_DATABASE}, against its answers from that database.
 */
class TableReaderTest {
  private static final Path DIR =
      Path.of(System.getProperty("tables.dir", "../conformance/golden/tables"));
  private static final int COUNT = 57;
  private static final Pattern FROM = Pattern.compile(" FROM ((?:\"[^\"]+\"\\.)?\"[^\"]+\")");
  private static final Pattern PARTITION =
      Pattern.compile("PARTITION BY (\"[^\"]+\"(?:, \"[^\"]+\")*)");
  private static final Pattern COLUMNS =
      Pattern.compile("^((?:SELECT \\* FROM \\()?SELECT )(\"[^\"]+\"(?:, \"[^\"]+\")*)");
  private static final Pattern MARK = Pattern.compile("\\$(\\d+)");
  /** As the TypeScript server of the recordings: sealed values are the same each time. */
  static final FieldCipher CIPHER =
      new FieldCipher("k", Map.of("k", new byte[32]))
          .with(
              text -> {
                try {
                  return Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(text), 12);
                } catch (NoSuchAlgorithmException e) {
                  throw new IllegalStateException(e);
                }
              });

  private static final Pattern ANY =
      Pattern.compile("= ANY\\((?:\\?|(CAST)\\(\\? AS BIGINT\\[\\]\\))\\)");

  private static final Pattern FIRST_RELATED =
      Pattern.compile("\\$with=[^&]*\\([^)]*\\$(?:limit|skip)=");

  static Database live() {
    return live("");
  }

  static ConnectionString address(String part) {
    return new ConnectionString(System.getenv("LIVE_DATABASE").replace("{part}", part));
  }

  /** {@code {part}} in the address is that part of a recording. */
  static Database live(String part) {
    String url = System.getenv("LIVE_DATABASE");
    if (url == null) {
      return null;
    }
    if (url.startsWith("mongodb:")) {
      ConnectionString address = address(part);
      return new MongoDatabase(MongoClients.create(address), address.getDatabase(), CIPHER);
    }
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(url.replace("{part}", part));
    return new JdbcDatabase(new HikariDataSource(config), null, CIPHER);
  }

  /** Answers with prepared rows and remembers the statements. */
  private static final class Recorder implements Database {
    @Override
    public FieldCipher cipher() {
      return TableReaderTest.CIPHER;
    }

    final List<Object> statements = new ArrayList<>();
    List<?> rows = List.of();

    /** The prepared rows of each table, by its name in SQL, also after its file. */
    final Map<String, List<?>> prepared;

    String file = "";

    Recorder(Map<String, List<?>> prepared) {
      this.prepared = prepared;
    }

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      statements.add(asRecorded(sql));
      if (sql.text().contains("__atscript_distance")) {
        return near(sql, columns);
      }
      if (!sql.text().contains(" LIMIT ?")) {
        return related(sql).stream()
            .map(row -> columns.stream().map(c -> object(row).get(c.name())).toArray())
            .toList();
      }
      long limit = ((Number) sql.params().get(sql.params().size() - (offset(sql) ? 2 : 1))).longValue();
      return rows.stream()
          .limit(limit)
          .map(row -> columns.stream().map(c -> object(row).get(c.name())).toArray())
          .toList();
    }

    private List<Object[]> near(Sql sql, List<AtColumn> columns) {
      int last = sql.params().size() - (offset(sql) ? 2 : 1);
      List<Object[]> out = new ArrayList<>();
      for (Object row : rows.subList(0, (int) Math.min(rows.size(), ((Number) sql.params().get(last)).longValue()))) {
        Object[] cells = columns.stream().map(c -> object(row).get(c.name())).toArray();
        cells[cells.length - 1] =
            (sql.text().contains("::vector")
                    ? List.of(0L, 0.1234567890123456, 1.7)
                    : List.of(0L, 1234.5678, 1000000L))
                .get(out.size());
        out.add(cells);
      }
      return out;
    }

    /** As the recorder answers: every row twice, a page of those of each group. */
    private List<?> related(Sql sql) {
      Matcher from = FROM.matcher(sql.text());
      assertTrue(from.find());
      List<?> rows = prepared.get(file + from.group(1));
      List<Object> twice = new ArrayList<>(rows == null ? prepared.get(from.group(1)) : rows);
      List<Object> reversed = new ArrayList<>(twice);
      Collections.reverse(reversed);
      twice.addAll(reversed);
      Matcher partition = PARTITION.matcher(sql.text());
      if (!partition.find()) {
        return twice;
      }
      boolean limited = sql.text().contains("\"__atscript_rn\" <= ?");
      List<Object> params = sql.params();
      long after = ((Number) params.get(params.size() - (limited ? 2 : 1))).longValue();
      long until = limited ? ((Number) params.get(params.size() - 1)).longValue() : Long.MAX_VALUE;
      String[] by = partition.group(1).split(", ");
      Map<Object, Long> seen = new HashMap<>();
      twice.removeIf(
          row -> {
            List<Object> group = new ArrayList<>();
            for (String name : by) {
              group.add(object(row).get(name.substring(1, name.length() - 1)));
            }
            long n = seen.merge(group, 1L, Long::sum);
            return n <= after || n > until;
          });
      return twice;
    }

    /** One array of keys is a list of them there. */
    private static Object asRecorded(Sql sql) {
      String text = sql.text();
      List<Object> params = new ArrayList<>();
      for (Object param : sql.params()) {
        if (param instanceof Sql.Array array) {
          params.addAll(array.values());
          boolean cast = ANY.matcher(text).results().findFirst().orElseThrow().group(1) != null;
          String marks =
              String.join(
                  ", ",
                  Collections.nCopies(array.values().size(), cast ? "CAST(? AS BIGINT)" : "?"));
          text = ANY.matcher(text).replaceFirst("IN (" + marks + ")");
        } else {
          params.add(param);
        }
      }
      return List.of(text, params);
    }

    private static boolean offset(Sql sql) {
      return sql.text().contains(" OFFSET ?");
    }

    @Override
    public long count(Sql sql) {
      statements.add(asRecorded(sql));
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
        assertThrows(IllegalArgumentException.class, () -> new TableReader(sealed, new Recorder(Map.of())));
    assertTrue(refused.getMessage().contains("cannot be @db.writeOnly"), refused.getMessage());
  }

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    compare(DIR, live(), 500);
  }

  @Test
  void answersAsItDoesFromSqlite() throws Exception {
    compare(SqliteTables.DIR, SqliteTables.open(), 500);
  }

  private static void compare(Path dir, Database live, int least) throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(dir.resolve("reads.json"))));
    List<?> bodies = (List<?>) golden.get("bodies");
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    int intended = 0;
    Map<String, List<?>> prepared = new HashMap<>();
    Map<String, AtTable> tables = new HashMap<>();
    object(golden.get("tables"))
        .forEach(
            (key, entry) -> {
              AtTable table = AtTable.of(graph.type(key.split("#")[0], key.split("#")[1]));
              for (String file : List.of("", key.split("#")[0])) {
                tables.put(file + table.quoted(), table);
                prepared.put(file + table.quoted(), (List<?>) object(entry).get("rows"));
              }
            });
    for (Map.Entry<String, Object> entry : object(golden.get("tables")).entrySet()) {
      String[] name = entry.getKey().split("#");
      Recorder database = new Recorder(prepared);
      database.file = name[0];
      AtTable table = AtTable.of(graph.type(name[0], name[1]));
      tables.put(name[0] + table.quoted(), table);
      // (no order is a total one there)
      if (live != null && table.unique().isEmpty()) {
        continue;
      }
      TableReader reader =
          new TableReader(
              table,
              live == null ? database : live,
              List.of(),
              () -> (text, at, index) -> new double[] {text.length(), text.charAt(0) / 10.0, -0.5},
              host(table), null, null);
      boolean computed = !table.host().names().isEmpty();
      for (Object raw : (List<?>) object(entry.getValue()).get("answers")) {
        List<?> answer = (List<?>) raw;
        String request = (String) answer.get(0);
        database.statements.clear();
        database.rows =
            ((Number) answer.get(1)).intValue() == 0
                ? List.of()
                : (List<?>) object(entry.getValue()).get("rows");
        List<String> kept = new ArrayList<>();
        String got = answer(reader, request, kept::add);
        String body = (String) bodies.get(((Number) answer.get(4)).intValue());
        if (differsOnPurpose(answer.get(2) + " " + body, got)
            || live instanceof MongoDatabase
                && betterOnMongo(request, answer.get(2) + " " + body, got)) {
          intended++;
          continue;
        }
        List<?> mayKeep = answer.subList(6, answer.size());
        if (got.startsWith("200 ") && !mayKeep.equals(kept)) {
          wrong.add(entry.getKey() + " " + request + "\n  may be kept " + mayKeep + ", got " + kept);
        }
        // (rows nobody asked an order for come in any; what an index finds is in order)
        boolean anyOrder =
            live != null
                && (request.startsWith("query") || request.contains("$with"))
                && !request.contains("$sort")
                && (!request.contains("$search=") || table.search().indexes(ReadRules.ALL).isEmpty());
        // (which related rows are among the first is left to the database then)
        boolean anyRows = anyOrder && FIRST_RELATED.matcher(request).find();
        String told = sorted(answer.get(2) + " " + body, anyOrder);
        String expected =
            (anyRows ? counted(told) : told)
                + "\n  "
                + (live != null || refusedEarlier(answer, got, database) || readsLess(table, request)
                    ? "[]"
                    : sql(
                        tables,
                        name[0],
                        request,
                        (List<?>) answer.get(5),
                        database.statements.size(),
                        computed));
        requests++;
        got = sorted(got, anyOrder);
        got = anyRows ? counted(got) : got;
        String done =
            readsLess(table, request) ? "[]" : AtJson.write(inOrder(database.statements, computed));
        if (!expected.equals(got + "\n  " + done)) {
          wrong.add(
              entry.getKey() + " " + request + "\n  expected " + expected + "\n  got      " + got
                  + "\n  " + done);
        }
      }
    }
    assertTrue(requests > least);
    System.out.println(
        requests + " requests, " + wrong.size() + " differences, " + intended + " intended");
    if (dir.equals(DIR) && System.getProperty("tables.report") != null) {
      Files.write(Path.of(System.getProperty("tables.report")), wrong);
    }
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  /** Gives each field the values of what it is computed from. */
  static HostValues host(AtTable table) {
    return (rows, fields) -> {
      for (Map<String, Object> row : rows) {
        for (String field : fields) {
          List<Object> values = new ArrayList<>();
          for (Object input : (List<?>) object(table.type().layout().get("host")).get(field)) {
            Object value = row;
            for (String key : ((String) input).split("\\.")) {
              value = value instanceof Map<?, ?> object ? object.get(key) : null;
            }
            values.add(value);
          }
          row.put(field, values);
        }
      }
    };
  }

  /**
   * The statements of the TypeScript server, with the marks of JDBC and all columns by name. It
   * counts the rows of every page, also of one that is not full and so tells their number, or that
   * is refused; and it reads a row beside counting what a search finds.
   */
  private static String sql(
      Map<String, AtTable> tables, String file, String request, List<?> statements, int sent,
      boolean sorted) {
    List<Object> out = new ArrayList<>();
    for (Object statement : statements) {
      List<?> parts = (List<?>) statement;
      // (a parameter for each mark, in the order of the marks)
      List<Object> params =
          MARK.matcher((String) parts.get(0))
              .results()
              .map(m -> ((List<?>) parts.get(1)).get(Integer.parseInt(m.group(1)) - 1))
              .map(Object.class::cast)
              .toList();
      String text = MARK.matcher((String) parts.get(0)).replaceAll("?");
      // (the name of the table does as well as another one for it)
      text = text.contains("__atscript_distance") ? byTable(text) : text;
      if (sent == statements.size() - 1
          && text.startsWith("SELECT COUNT(*)") != request.contains("$count")) {
        continue;
      }
      if (text.contains("SELECT * FROM \"") || text.contains("SELECT *, ")) {
        Matcher from = FROM.matcher(text);
        assertTrue(from.find());
        AtTable table = tables.get(file + from.group(1));
        String all =
            String.join(
                ", ",
                (table == null ? tables.get(from.group(1)) : table).columns().values().stream()
                    .map(c -> Sql.quote(c.name()))
                    .toList());
        text = text.replace("SELECT p.*, ", "SELECT p." + all.replace(", ", ", p.") + ", ");
        text =
            text.replace("SELECT * FROM \"", "SELECT " + all + " FROM \"")
                .replace("SELECT *, ", "SELECT " + all + ", ");
      }
      out.add(List.of(text, params));
    }
    return AtJson.write(inOrder(out, sorted));
  }

  private static final Pattern KEY =
      Pattern.compile("\"t\"\\.(\"[^\"]+\") AS (\"__atscript_key\\d\")");
  private static final Pattern MEANING =
      Pattern.compile(
          "^SELECT (.*?) FROM \\(SELECT \\* FROM \\(SELECT (?:\"t\"\\.\\*, )?(.*)\\) AS \"_d\" WHERE"
              + " \"__atscript_distance\" IS NOT NULL\\) AS \"_v\"( WHERE .*? <= \\?)?(.*)$");

  private static String byTable(String text) {
    Matcher meaning = MEANING.matcher(text);
    if (meaning.find()) {
      // (one query around the rows does as well as two)
      String names = meaning.group(1);
      boolean count = names.startsWith("COUNT");
      String shown = names.equals("*") ? "\"t\".*, " : count ? "" : names.replace("\"_v\".\"__atscript_distance\"", "");
      text =
          "SELECT " + (count ? names : "*") + " FROM (SELECT " + shown.replace("\"_v\".", "")
              + meaning.group(2) + ") AS \"_v\" WHERE \"__atscript_distance\" IS NOT NULL"
              + (meaning.group(3) == null ? "" : " AND " + meaning.group(3).substring(7))
              + meaning.group(4);
    }
    Matcher alias = Pattern.compile("FROM (\\S+) AS \"t\"").matcher(text);
    assertTrue(alias.find());
    // (there a key nobody asked for is read by a name of its own)
    for (Matcher key = KEY.matcher(text); key.find(); key = KEY.matcher(text)) {
      text = text.replace(key.group(), key.group(1)).replace(key.group(2), key.group(1));
    }
    return text.replace("= \"t\".", "= " + alias.group(1) + ".")
        .replace("\"t\".", "")
        .replace(" AS \"t\"", "");
  }

  /**
   * Relations are loaded at the same time there, so their statements come in any order. The keys they
   * are joined by may be read first or last. In a condition on related rows only large numbers are
   * cast there, whatever the column; here all are, where the column is a small one.
   *
   * @param sorted what computed fields need may be read first or last
   */
  private static List<Object> inOrder(List<Object> statements, boolean sorted) {
    List<Object> out = new ArrayList<>();
    for (Object statement : statements) {
      String text = (String) ((List<?>) statement).get(0);
      if (sorted || statements.size() > 1) {
        text =
            COLUMNS
                .matcher(text)
                .replaceFirst(
                    m ->
                        Matcher.quoteReplacement(
                            m.group(1)
                                + String.join(", ", new TreeSet<>(List.of(m.group(2).split(", "))))));
      }
      text = text.contains("\"_rf1\"") ? text.replace("CAST(? AS BIGINT)", "?") : text;
      out.add(List.of(text, ((List<?>) statement).get(1)));
    }
    if (out.size() < 3) {
      return out;
    }
    out.subList(1, out.size()).sort(Comparator.comparing(AtJson::write));
    return out;
  }

  /** Of an object that is left out it reads a field another one is computed from, not all of them. */
  private static boolean readsLess(AtTable table, String request) {
    return table.host().names().stream()
        .flatMap(name -> table.host().sources(name).stream())
        .anyMatch(
            path -> path.contains(".") && request.contains("-" + path.substring(0, path.indexOf('.'))));
  }

  /** The other server refuses what is wrong with a relation after its first read, this one before. */
  private static boolean refusedEarlier(List<?> answer, String got, Recorder database) {
    return ((String) answer.get(0)).contains("$with")
        && got.startsWith("400")
        && database.statements.isEmpty();
  }

  /**
   * Where this server answers otherwise and should. The other one looks for an index only when it
   * needs it: not for a term of no words, and not before it has found something else to refuse.
   */
  private static boolean differsOnPurpose(String expected, String got) {
    // (without vectors in the database, the other server does not tell a client what is wrong)
    return got.contains("\"path\":\"$vector\"") && expected.matches("(?s)200 (\\[\\]|0)|[45]00.*")
        // (a time past the calendar of MySQL, in words of its own)
        || got.contains("Invalid date or time") && expected.contains("Invalid date or time")
        || got.contains("\"path\":\"$index\"") && !expected.contains("\"path\":\"$index\"");
  }

  /** What the TypeScript server gets wrong on MongoDB, or answers unlike on other databases. */
  private static boolean betterOnMongo(String request, String expected, String got) {
    boolean related = request.contains("$with=");
    boolean found = expected.startsWith("200 ");
    // (a server without Atlas Search)
    return expected.startsWith("500 ") && got.startsWith("501 ")
        // (of an object that may be null an empty one is left there when all in it is excluded)
        || request.contains("-amount.value,-amount.unit") && expected.contains("\"amount\":{}")
        // (which of the rows that are equal in an order come first is not said)
        || related && found && request.matches(".*\\$with=(remarks|readings)\\(\\$sort=\\w+:first&\\$limit=2\\)");
  }

  /** An answer with the keys of its objects in order: the order means nothing to a client. */
  private static String sorted(String answer, boolean rowsToo) {
    int at = answer.indexOf(' ') + 1;
    Object body = sorted(AtJson.parse(answer.substring(at)));
    if (rowsToo && body instanceof List<?> rows) {
      body = unordered(rows);
    }
    return answer.substring(0, at) + AtJson.write(body);
  }

  /** Rows with the number of their related rows in place of these. */
  private static String counted(String answer) {
    int at = answer.indexOf(' ') + 1;
    if (!(AtJson.parse(answer.substring(at)) instanceof List<?> rows)) {
      return answer;
    }
    List<?> out = rows.stream().map(TableReaderTest::counted).toList();
    return answer.substring(0, at) + AtJson.write(unordered(out));
  }

  private static Object counted(Object row) {
    if (!(row instanceof Map<?, ?> fields)) {
      return row;
    }
    Map<String, Object> out = new TreeMap<>(object(fields));
    out.replaceAll(
        (name, value) ->
            value instanceof List<?> list && list.stream().allMatch(Map.class::isInstance)
                ? list.size()
                : counted(value));
    return out;
  }

  /** Rows in an order of their own, and so the related rows in each. */
  private static List<Object> unordered(List<?> rows) {
    List<Object> out = new ArrayList<>();
    for (Object row : rows) {
      Object known = row;
      if (row instanceof Map<?, ?> fields) {
        Map<String, Object> copy = new TreeMap<>(object(fields));
        copy.replaceAll(
            (name, value) ->
                value instanceof List<?> list && list.stream().allMatch(Map.class::isInstance)
                    ? unordered(list)
                    : value);
        known = copy;
      }
      out.add(known);
    }
    out.sort(Comparator.comparing(AtJson::write));
    return out;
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

  static String answer(TableReader reader, String request) {
    return answer(reader, request, kept -> {});
  }

  private static String answer(TableReader reader, String request, Consumer<String> kept) {
    int mark = request.indexOf('?');
    String path = mark < 0 ? request : request.substring(0, mark);
    String query = mark < 0 ? null : request.substring(mark + 1);
    try {
      Object body =
          switch (path) {
            case "query" -> reader.query(query, ReadRules.ALL, ActionRules.ALL, kept);
            case "pages" -> reader.pages(query, ReadRules.ALL, ActionRules.ALL, kept);
            case "one" -> reader.one(query, ReadRules.ALL, ActionRules.ALL, kept);
            case "geo" -> reader.geo(query, ReadRules.ALL, ActionRules.ALL, kept);
            default ->
                reader.one(
                    URLDecoder.decode(
                        path.substring("one/".length()).replace("+", "%2B"),
                        StandardCharsets.UTF_8),
                    query,
                    ReadRules.ALL,
                    ActionRules.ALL,
                    kept);
          };
      return "200 " + AtJson.write(body);
    } catch (MongoException e) {
      return "500 " + AtJson.write(Map.of("message", String.valueOf(e.getMessage())));
    } catch (RequestException e) {
      return e.status() + " " + AtJson.write(e.body());
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
