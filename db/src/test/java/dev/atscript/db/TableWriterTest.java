package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Write requests against the answers of the TypeScript controller and what it sent to the database.
 * With a {@code LIVE_DATABASE}, against the rows it left there.
 */
class TableWriterTest {
  private static final Path DIR =
      Path.of(System.getProperty("tables.dir", "../conformance/golden/tables"));

  /** Takes back what a request stored. */
  private static final class Undo extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  /** Answers as the database of the recording did and keeps the writes. */
  private static final class Recorder implements Database {
    @Override
    public FieldCipher cipher() {
      return TableReaderTest.CIPHER;
    }

    private static final Pattern TABLE = Pattern.compile(" FROM (\\S+)");
    final List<Object> writes = new ArrayList<>();
    List<?> recorded = List.of();
    /** One row of each table that has any, by the name of the table in SQL. */
    Map<String, Object> rows = Map.of();

    private Map<String, Object> row(Sql sql) {
      Matcher table = TABLE.matcher(sql.text());
      return table.find() ? object(rows.get(table.group(1))) : null;
    }

    boolean finds(String sql) {
      return row(new Sql(sql, List.of())) != null;
    }

    private Map<String, Object> next(Sql sql) {
      writes.add(List.of(sql.text(), sql.params()));
      return writes.size() <= recorded.size() ? object(recorded.get(writes.size() - 1)) : Map.of();
    }

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      List<?> rows =
          sql.text().startsWith("SELECT")
              ? row(sql) == null ? List.of() : List.of(row(sql))
              : (List<?>) next(sql).getOrDefault("rows", List.of());
      return rows.stream()
          .map(row -> columns.stream().map(c -> object(row).get(c.name())).toArray())
          .toList();
    }

    @Override
    public long count(Sql sql) {
      return row(sql) == null ? 0 : 1;
    }

    @Override
    public long update(Sql sql) {
      if (sql.text().contains("SAVEPOINT")) {
        return 0;
      }
      // (removing nothing is no change: nobody asks who tried)
      if (sql.text().startsWith("DELETE") && row(sql) == null) {
        return 0;
      }
      Map<String, Object> answer = next(sql);
      return ((Number) answer.getOrDefault("changed", 0)).longValue();
    }

    @Override
    public <T> T transaction(Supplier<T> work) {
      return work.get();
    }

    @Override
    public String columnType(AtTable table, AtColumn column) {
      return "jsonb";
    }
  }

  private record Outcome(int requests, List<String> wrong) {}

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    // (each part of a recording has a database of its own)
    compare(DIR, TableReaderTest::live, 500);
  }

  @Test
  void answersAsItDoesToSqlite() throws Exception {
    Database database = SqliteTables.open();
    compare(SqliteTables.DIR, part -> database, 500);
  }

  private static void compare(Path dir, Function<String, Database> live, int least)
      throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    List<Path> files;
    try (Stream<Path> all = Files.list(dir)) {
      files =
          all.filter(file -> file.getFileName().toString().matches("writes(\\.\\d+)?\\.json"))
              .sorted()
              .toList();
    }
    List<Outcome> outcomes =
        files.parallelStream().map(file -> replay(graph, file, live)).toList();
    int requests = outcomes.stream().mapToInt(Outcome::requests).sum();
    List<String> wrong = outcomes.stream().flatMap(outcome -> outcome.wrong.stream()).toList();
    assertTrue(requests > least);
    if (dir.equals(DIR) && System.getProperty("tables.report") != null) {
      // (half of a character cannot be written)
      Files.write(
          Path.of(System.getProperty("tables.report")),
          wrong.stream().map(text -> text.replaceAll("[\\ud800-\\udfff]", "?")).toList());
    }
    System.out.println(requests + " writes, " + wrong.size() + " differences");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  private static Outcome replay(AtGraph graph, Path file, Function<String, Database> databases) {
    Map<String, Object> golden;
    try {
      golden = object(AtJson.parse(Files.readString(file)));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    String part = file.getFileName().toString().replaceAll("\\D", "");
    List<?> texts = (List<?>) golden.get("texts");
    Clock clock =
        Clock.fixed(
            Instant.ofEpochMilli(((Number) golden.get("now")).longValue()), ZoneOffset.UTC);
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    Database live = databases.apply(part);
    MongoTrace trace =
        live instanceof MongoDatabase
            ? new MongoTrace(TableReaderTest.address(part))
            : null;
    for (Map.Entry<String, Object> entry : object(golden.get("tables")).entrySet()) {
      String[] name = entry.getKey().split("#");
      Map<String, Object> recording = object(entry.getValue());
      Recorder recorder = new Recorder();
      AtTable table = AtTable.of(graph.type(name[0], name[1]));
      Map<String, Object> meta =
          TableMeta.of(table, "/", ReadRules.ALL, EnumSet.allOf(WriteAction.class));
      for (String write : List.of("insert", "replace", "update", "remove")) {
        assertEquals(object(recording.get("crud")).get(write), object(meta.get("crud")).get(write));
      }
      TableWriter writer =
          new TableWriter(
              table, live == null ? recorder : live, clock, () -> (String) golden.get("uuid"));
      List<Object> before = live == null || trace != null ? List.of() : lines(live, recording);
      for (Object raw : (List<?>) recording.get("answers")) {
        List<?> answer = (List<?>) raw;
        String method = (String) answer.get(0);
        String at = (String) answer.get(1);
        String sent = AtJson.write(answer.get(2));
        String expected =
            answer.get(4) + " " + canonical(AtJson.parse(text(texts, answer.get(5))));
        String got;
        String did;
        String done;
        if (live == null) {
          recorder.writes.clear();
          recorder.rows = rows(recording, ((Number) answer.get(3)).intValue());
          recorder.recorded =
              ((List<?>) answer.get(6))
                  .stream()
                      .map(TableWriterTest::object)
                      .peek(write -> write.put("sql", text(texts, write.get("sql"))))
                      .filter(
                          write ->
                              !((String) write.get("sql")).startsWith("DELETE")
                                  || recorder.finds((String) write.get("sql")))
                      .toList();
          got = answer(writer, method, at, answer.get(2));
          did =
              writes(
                  recorder.recorded.stream()
                      .map(TableWriterTest::object)
                      .map(write -> (Object) List.of(write.get("sql"), write.get("params")))
                      .toList());
          done = writes(recorder.writes);
        } else if (trace != null) {
          got = answer(writer, method, at, answer.get(2));
          List<List<String>> changed = trace.takeBack();
          String[] here = documents(got, changed, sent);
          String[] there = documents(expected, answer.get(6), sent);
          got = here[0];
          expected = there[0];
          did = there[1];
          done = here[1];
          // (where the oldest rows make room there is no transaction to take the first ones back)
          if (!table.capped() && got.charAt(0) != '2' && !done.equals("[[], []]") && !done.contains("__atscript_counters")) {
            wrong.add(entry.getKey() + " " + method + " " + at + " " + sent + " [left]\n  expected nothing\n  \n  got      " + got + "\n  " + done);
          }
        } else {
          String[] both = live(live, writer, recording, before, method, at, answer.get(2));
          String[] theirs = ranked(expected, answer.get(6));
          expected = theirs[0];
          both = ranked(both[0], both[1] == null ? null : AtJson.parse(both[1]));
          got = withoutNewIds(both[0], sent);
          expected = withoutNewIds(expected, sent);
          expected = table.primaryKey().isEmpty() ? withoutRowIds(expected) : expected;
          if (table.dialect() == MysqlDialect.INSTANCE) {
            // (there the other side counts the rows whose values differ now, here all it wrote)
            expected = expected.replaceAll("\"modifiedCount\":\\d+", "\"modifiedCount\":0");
            got = got.replaceAll("\"modifiedCount\":\\d+", "\"modifiedCount\":0");
          }
          did = changes(theirs[1] == null ? null : AtJson.parse(theirs[1]), sent);
          done = changes(both[1] == null ? null : AtJson.parse(both[1]), sent);
          if (table.dialect() == MssqlDialect.INSTANCE) {
            // (Node stores half a character, Java a mark in its place; and the driver of Java takes the
            // character behind a stored half for the other one, here the quote)
            did = Dialect.wellFormed(did).replace("\uFFFD\"", "\uFFFD");
            done = done.replace("\uFFFD\"", "\uFFFD");
          }
        }
        requests++;
        // (what a refused request did is taken back; and each side has its own way to find the row
        // to remove by one key of several)
        if (got.charAt(0) != '2'
            || method.equals("DELETE") && live == null && table.rowIds().size() > 1) {
          did = "";
          done = "";
        }
        if (!(expected.equals(got) && did.equals(done)) && !differsOnPurpose(table, expected, got)) {
          wrong.add(
              entry.getKey() + " " + method + " " + at + " " + sent + " [" + answer.get(3)
                  + "]\n  expected " + expected + "\n  " + did
                  + "\n  got      " + got + "\n  " + done);
        }
      }
    }
    return new Outcome(requests, wrong);
  }

  /** The rows there are: of no table, of all, or of the one the request is about. */
  private static Map<String, Object> rows(Map<String, Object> recording, int found) {
    Map<String, Object> all = object(recording.get("rows"));
    Object own = recording.get("table");
    return found == 0 ? Map.of() : found == 1 ? all : Map.of((String) own, all.get(own));
  }

  /** The answer, and the rows it took away and the new ones; the database stays as it was. */
  private static String[] live(
      Database database,
      TableWriter writer,
      Map<String, Object> recording,
      List<Object> before,
      String method,
      String at,
      Object body) {
    String[] got = new String[2];
    try {
      database.transaction(
          () -> {
            if (recording.get("restart") != null) {
              database.select(new Sql((String) recording.get("restart"), List.of()), LINE);
            }
            got[0] = answer(writer, method, at, body);
            if (got[0].charAt(0) == '2') {
              List<Object> now = lines(database, recording);
              got[1] =
                  AtJson.write(
                      List.of(
                          before.stream().filter(line -> !now.contains(line)).toList(),
                          now.stream().filter(line -> !before.contains(line)).toList()));
            }
            throw new Undo();
          });
    } catch (Undo e) {
      // (as meant)
    }
    if (recording.get("recount") instanceof List<?> counters
        && LARGE_ID.matcher(AtJson.write(body)).find()) {
      counters.forEach(sql -> database.update(new Sql((String) sql, List.of())));
    }
    return got;
  }

  private static final Pattern OBJECT_IDS = Pattern.compile("(?<![\\da-f])[\\da-f]{24}(?![\\da-f])");
  /** The new ids of a time series, packed. */
  private static final Pattern PACKED_IDS =
      Pattern.compile("\"_id\":\\{\"\\$binary\":\\{\"base64\":\"[^\"]+\",\"subType\":\"07\"}}");

  private static final Pattern FLOATING = Pattern.compile("(?<=\\{\"\\$numberDouble\":\")[^\"]+");

  /** An answer and what it did to the documents, with new ids by their order. */
  private static String[] documents(String answer, Object changes, String sent) {
    List<?> both = (List<?>) changes;
    Map<String, String> names = new LinkedHashMap<>();
    String old = AtJson.write(both.get(0));
    Function<String, String> plain =
        text ->
            FLOATING
                .matcher(
                    OBJECT_IDS
                        .matcher(text)
                        .replaceAll(
                            id ->
                                old.contains(id.group()) || sent.contains(id.group())
                                    ? id.group()
                                    : names.computeIfAbsent(
                                        id.group(), one -> "new " + names.size())))
                .replaceAll(n -> Double.toString(Double.parseDouble(n.group())));
    String told = plain.apply(answer);
    List<List<String>> out = new ArrayList<>();
    for (Object lines : both) {
      List<String> texts = new ArrayList<>();
      ((List<?>) lines)
          .forEach(line -> texts.add(PACKED_IDS.matcher((String) line).replaceAll("\"_id\":0")));
      // (by what they hold: new ids are not the same each time)
      texts.sort(java.util.Comparator.comparing(line -> OBJECT_IDS.matcher(line).replaceAll("")));
      out.add(texts.stream().map(plain).toList());
    }
    return new String[] {told, out.toString()};
  }

  private static final Pattern UUIDS =
      Pattern.compile("[\\da-f]{8}-[\\da-f]{4}-4[\\da-f]{3}-[\\da-f]{4}-[\\da-f]{12}");

  /** The database makes other ids each time: those of the samples start with one letter or digits. */
  private static String withoutNewIds(String text, String sent) {
    return UUIDS
        .matcher(text)
        .replaceAll(
            id ->
                id.group().matches("(aaaaaaaa|bbbbbbbb|123e4567).*") || sent.contains(id.group())
                    ? id.group()
                    : "new");
  }

  /** (as in {@code writes.ts}) */
  private static final Pattern LARGE_ID = Pattern.compile("\"id\":\\d{9,}");

  // (not nine digits within a UUID)
  private static final Pattern COUNTED = Pattern.compile("(?<![\\da-f-])4\\d{8}(?![\\da-f])");

  /** Counters that no transaction takes back: the ids made are compared by their order. */
  private static String[] ranked(String answer, Object changes) {
    String[] out = {answer, changes == null ? null : AtJson.write(changes)};
    List<String> ids =
        COUNTED.matcher(answer + " " + out[1]).results().map(MatchResult::group).distinct().sorted()
            .toList();
    for (int i = 0; i < out.length && !ids.isEmpty(); i++) {
      if (out[i] != null) {
        out[i] =
            COUNTED.matcher(out[i])
                .replaceAll(id -> id.group().substring(0, 3) + "#" + ids.indexOf(id.group()));
      }
    }
    return out;
  }

  /** SQLite numbers rows without a key too: of no use to a client, and no other database does. */
  private static String withoutRowIds(String answer) {
    Matcher list = Pattern.compile("(?<=\"insertedIds\":\\[)[\\d,]+").matcher(answer);
    return list.replaceAll(ids -> ids.group().replaceAll("\\d+", "null"))
        .replaceAll(",?\"insertedId\":\\d+", "");
  }

  /** The rows gone and the new ones, in an order that does not depend on ids. */
  private static String changes(Object lists, String sent) {
    if (lists == null) {
      return "";
    }
    return ((List<?>) lists)
        .stream()
            .map(
                lines ->
                    ((List<?>) lines)
                        .stream().map(line -> withoutNewIds((String) line, sent)).sorted().toList())
            .toList()
            .toString();
  }

  /** All rows of a table, as text. */
  private static List<Object> lines(Database database, Map<String, Object> recording) {
    return database.select(new Sql((String) recording.get("dump"), List.of()), LINE).stream()
        .map(cells -> cells[0])
        .toList();
  }

  private static final List<AtColumn> LINE =
      List.of(
          new AtColumn(
              Map.of(
                  "path", "line", "column", "line", "design", "string", "sql", "TEXT", "node",
                  AtGraph.load(TableReader.class, "controls.json").type("controls.as", "OneControls")),
              PostgresDialect.INSTANCE,
              false,
              false));

  private static boolean differsOnPurpose(AtTable table, String expected, String got) {
    // (MongoDB: half of a character is stored as none, and the id told is the one stored)
    if (got.contains("\"insertedId\":\"\uFFFD\"")) {
      return true;
    }
    // MySQL: a time past its calendar, in words of its own, and a value no column holds in a row that
    // is there already (inside a transaction, as here, the other one looks for the row first)
    return expected.contains("Invalid date or time") && got.contains("Invalid date or time")
        // (and of a row with such a time and a number out of range, one says the one, one the other)
        || expected.contains(RequestException.OUT_OF_RANGE) && got.contains("Invalid date or time")
        // (SQL Server, of rows with a key that is taken and a number out of range: the same)
        || table.dialect() == MssqlDialect.INSTANCE
            && expected.contains("\"UNIQUE\"")
            && got.contains(RequestException.OUT_OF_RANGE)
        || expected.contains("\"matchedCount\":0")
            && (got.contains(RequestException.OUT_OF_RANGE) || got.contains("Invalid date or time"))
        || expected.contains("\"conflict")
            && (got.startsWith("500")
                || got.contains(RequestException.OUT_OF_RANGE)
                || got.contains("Invalid date or time"));
  }

  private static String answer(TableWriter writer, String method, String at, Object body) {
    int mark = at.indexOf('?');
    String path = mark < 0 ? at : at.substring(0, mark);
    String query = mark < 0 ? null : at.substring(mark + 1);
    ReadRules reads = ReadRules.ALL;
    WriteRules writes = WriteRules.ALL;
    try {
      return switch (method) {
        case "POST" -> "201 " + canonical(writer.insert(body, query, reads, writes));
        case "PUT" -> "200 " + canonical(writer.replace(body, reads, writes));
        case "PATCH" -> "200 " + canonical(writer.update(body, reads, writes));
        default ->
            "200 "
                + canonical(
                    path.equals("/")
                        ? writer.removeByKey(query, reads, writes)
                        : writer.remove(
                            URLDecoder.decode(path.substring(1), StandardCharsets.UTF_8),
                            reads,
                            writes));
      };
    } catch (RequestException e) {
      return e.status() + " " + canonical(e.body());
    } catch (DatabaseException | com.mongodb.MongoException e) {
      // (what is wrong is for the log, not for a client)
      return "500 "
          + canonical(
              Map.of(
                  "error", "Internal Server Error", "message", "Internal Server Error",
                  "statusCode", 500));
    } catch (ValidationException e) {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("message", e.getMessage());
      out.put("statusCode", 400);
      out.put("errors", e.errors().stream().map(ValidationError::toMap).toList());
      out.put("error", "Bad Request");
      return "400 " + canonical(out);
    }
  }

  private static String text(List<?> texts, Object at) {
    return (String) texts.get(((Number) at).intValue());
  }

  // ── Statements ────────────────────────────────────────────────────────────

  private static final Pattern INSERT =
      Pattern.compile("(INSERT INTO .*?) \\((.*?)\\) VALUES (.*?)( ON CONFLICT.*?)?( RETURNING.*)?");
  private static final Pattern UPDATE = Pattern.compile("(UPDATE .*?) SET (.*?) WHERE (.*)");
  private static final Pattern MARK = Pattern.compile("\\$\\d+|\\?");

  /** Statements by what they do: the order of columns is up to each side. */
  private static String writes(List<Object> statements) {
    List<Object> out = new ArrayList<>();
    for (Object statement : statements) {
      String sql = (String) ((List<?>) statement).get(0);
      List<Object> params = new ArrayList<>((List<?>) ((List<?>) statement).get(1));
      Matcher insert = INSERT.matcher(sql);
      Matcher update = UPDATE.matcher(sql);
      if (insert.matches()) {
        out.add(insert.group(1) + insert.group(4) + sorted(insert.group(5)));
        for (String tuple : insert.group(3).split("\\), \\(")) {
          Map<String, Object> row = new TreeMap<>();
          String[] marks = tuple.replaceAll("^\\(|\\)$", "").split(", ");
          for (int i = 0; i < marks.length; i++) {
            if (!marks[i].equals("DEFAULT")) {
              row.put(insert.group(2).split(", ")[i], params.remove(0));
            }
          }
          out.add(row);
        }
      } else if (update.matches()) {
        Map<String, Object> set = new TreeMap<>();
        for (String one : update.group(2).split(", (?=\"[^\"]*\" = )")) {
          boolean given = MARK.matcher(one).find();
          set.put(MARK.matcher(one).replaceAll("?"), given ? params.remove(0) : "");
        }
        out.add(List.of(update.group(1), set, MARK.matcher(update.group(3)).replaceAll("?"), params));
      } else {
        out.add(List.of(MARK.matcher(sql).replaceAll("?"), params));
      }
    }
    return AtJson.write(out);
  }

  private static String sorted(String returning) {
    return returning == null
        ? ""
        : String.join(
            ",", new java.util.TreeSet<>(List.of(returning.replace(" RETURNING ", "").split(", "))));
  }

  private static String canonical(Object value) {
    return Values.canonical(value);
  }

  private static Map<String, Object> object(Object raw) {
    return Values.object(raw);
  }
}
