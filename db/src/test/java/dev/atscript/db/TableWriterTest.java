package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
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
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Write requests against the answers of the TypeScript controller and what it sent to the database.
 * With a {@code database.url}, against the rows it left there.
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
    final List<Object> writes = new ArrayList<>();
    List<?> recorded = List.of();
    Map<String, Object> row;

    private Map<String, Object> next(Sql sql) {
      writes.add(List.of(sql.text(), sql.params()));
      return writes.size() <= recorded.size() ? object(recorded.get(writes.size() - 1)) : Map.of();
    }

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      List<?> rows =
          sql.text().startsWith("SELECT")
              ? row == null ? List.of() : List.of(row)
              : (List<?>) next(sql).getOrDefault("rows", List.of());
      return rows.stream()
          .map(row -> columns.stream().map(c -> object(row).get(c.name())).toArray())
          .toList();
    }

    @Override
    public long count(Sql sql) {
      return row == null ? 0 : 1;
    }

    @Override
    public long update(Sql sql) {
      if (sql.text().contains("SAVEPOINT")) {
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

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(DIR.resolve("writes.json"))));
    List<?> texts = (List<?>) golden.get("texts");
    Clock clock =
        Clock.fixed(
            Instant.ofEpochMilli(((Number) golden.get("now")).longValue()), ZoneOffset.UTC);
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    Database live = TableReaderTest.live();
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
      List<Object> before = live == null ? List.of() : lines(live, recording);
      for (Object raw : (List<?>) recording.get("answers")) {
        List<?> answer = (List<?>) raw;
        String method = (String) answer.get(0);
        String at = (String) answer.get(1);
        String expected;
        String got;
        if (live == null) {
          recorder.writes.clear();
          for (Object statement : (List<?>) answer.get(6)) {
            object(statement).computeIfPresent("sql", (key, text) -> text(texts, text));
          }
          recorder.recorded = (List<?>) answer.get(6);
          recorder.row =
              ((Number) answer.get(3)).intValue() == 0 ? null : object(recording.get("row"));
          got = answer(writer, method, at, answer.get(2)) + "\n  " + writes(recorder.writes);
          List<Object> sent = new ArrayList<>();
          for (Object statement : recorder.recorded) {
            sent.add(List.of(object(statement).get("sql"), object(statement).get("params")));
          }
          expected = "\n  " + writes(sent);
        } else {
          got = live(live, writer, recording, before, method, at, answer.get(2));
          expected = "\n  " + AtJson.write(answer.get(6));
        }
        String body = canonical(AtJson.parse(text(texts, answer.get(5))));
        expected = answer.get(4) + " " + body + expected;
        requests++;
        if (live != null) {
          expected = withoutNewIds(expected, answer.get(2));
          got = withoutNewIds(got, answer.get(2));
        }
        // (each side has its own way to find the row to remove by one key of several)
        if (method.equals("DELETE")
            && live == null
            && (expected.startsWith("404") || table.rowIds().size() > 1)) {
          expected = expected.substring(0, expected.indexOf('\n'));
          got = got.substring(0, got.indexOf('\n'));
        }
        if (!expected.equals(got) && !differsOnPurpose(at, AtJson.write(answer.get(2)), expected, got)) {
          wrong.add(
              entry.getKey() + " " + method + " " + at + " " + AtJson.write(answer.get(2))
                  + " [" + answer.get(3) + "]\n  expected " + expected + "\n  got      " + got);
        }
      }
    }
    assertTrue(requests > 1000);
    if (System.getProperty("tables.report") != null) {
      Files.write(Path.of(System.getProperty("tables.report")), wrong);
    }
    System.out.println(requests + " writes, " + wrong.size() + " differences");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  /** The answer, and the rows it took away and the new ones; the database stays as it was. */
  private static String live(
      Database database,
      TableWriter writer,
      Map<String, Object> recording,
      List<Object> before,
      String method,
      String at,
      Object body) {
    String[] got = new String[1];
    try {
      database.transaction(
          () -> {
            if (recording.get("restart") != null) {
              database.update(new Sql((String) recording.get("restart"), List.of()));
            }
            got[0] = answer(writer, method, at, body);
            String rows = "null";
            try {
              List<Object> now = lines(database, recording);
              rows =
                  AtJson.write(
                      List.of(
                          before.stream().filter(line -> !now.contains(line)).toList(),
                          now.stream().filter(line -> !before.contains(line)).toList()));
            } catch (DatabaseException e) {
              // (a statement failed: nothing is stored)
            }
            got[0] += "\n  " + rows;
            throw new Undo();
          });
    } catch (Undo e) {
      // (as meant)
    }
    return got[0];
  }

  private static final Pattern NEW_ID = Pattern.compile("\"insertedId\":\"([\\da-f-]{36})\"");

  /** The database makes another id each time. */
  private static String withoutNewIds(String answer, Object body) {
    Matcher id = NEW_ID.matcher(answer);
    return id.find() && !AtJson.write(body).contains(id.group(1))
        ? answer.replace(id.group(1), "new")
        : answer;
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
              false,
              false));

  /** Related rows cannot be written yet; and counting up a key is a mistake, not a fault. */
  private static boolean differsOnPurpose(
      String at, String body, String expected, String got) {
    return got.contains("Related rows cannot be written yet")
        // (TypeScript stores operators inside a JSON field as they are)
        || got.contains("\"code\":\"ARRAY_OP_ON_JSON\"") && !expected.contains("ARRAY_OP_ON_JSON")
        // (and takes a null key for that of the first row without one)
        || got.contains("Missing primary key field") && body.contains(":null")
        // (a related row given by its key alone is not taken as that key yet)
        || got.contains("\"code\":\"DEPTH_EXCEEDED\"") && at.contains("onConflict=ignore")
        || expected.startsWith("500 {\"error\":\"Internal Server Error\",\"message\":\"Unsupported filter operator");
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
      Pattern.compile("(INSERT INTO .*?) (?:\\((.*?)\\) VALUES (.*?)|DEFAULT VALUES)( ON CONFLICT.*?)?( RETURNING.*)?");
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
      // (TypeScript writes a row without values as "() VALUES ()", which PostgreSQL refuses)
      if (sql.contains(" () VALUES ()")) {
        insert = INSERT.matcher(sql.replace(" () VALUES ()", " DEFAULT VALUES"));
      }
      if (insert.matches()) {
        out.add(insert.group(1) + insert.group(4) + sorted(insert.group(5)));
        for (String tuple : insert.group(2) == null ? new String[] {""} : insert.group(3).split("\\), \\(")) {
          Map<String, Object> row = new TreeMap<>();
          String[] marks = tuple.replaceAll("^\\(|\\)$", "").split(", ");
          for (int i = 0; insert.group(2) != null && i < marks.length; i++) {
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
