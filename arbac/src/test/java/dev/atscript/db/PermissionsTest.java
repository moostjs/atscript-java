package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.GovernedTable;
import dev.atscript.arbac.Permissions;
import dev.atscript.arbac.Recorded;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Requests of users with random roles against the answers of the ARBAC controllers of TypeScript, and
 * what they changed in the database: conformance/arbac-tables.ts.
 */
class PermissionsTest {
  private static final Path DIR = Path.of("../conformance/golden/sqlite");

  private static final class Undo extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  /** A table, served as its controller does. */
  private record Served(GovernedTable governed, TableReader reader, TableWriter writer) {}

  private final Database database = open();
  private final Map<String, Served> tables = new HashMap<>();
  private final Map<String, Object> golden;
  private final GovernedTable.Registry registry;
  private final Map<String, String> paths = new HashMap<>();
  private final List<Object> before;

  PermissionsTest() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    golden =
        object(
            AtJson.parse(
                Files.readString(
                    Path.of(
                        System.getProperty(
                            "arbac.cases", DIR.resolve("arbac.json").toString())))));
    Clock clock =
        Clock.fixed(
            Instant.ofEpochMilli(((Number) golden.get("now")).longValue()), ZoneOffset.UTC);
    object(golden.get("mounts"))
        .forEach(
            (name, resource) -> {
              String[] at = name.split("#");
              AtTable table = AtTable.of(graph.type(at[0], at[1]));
              paths.put(table.type().id(), "/" + resource);
              tables.put(
                  name,
                  new Served(
                      new GovernedTable(table, (String) resource),
                      new TableReader(
                          table, database, List.of(), () -> null, host(table), null, null),
                      table.view() && table.entry() == null
                          ? null
                          : new TableWriter(
                              table,
                              database,
                              clock,
                              () -> "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d")));
            });
    registry =
        new GovernedTable.Registry(tables.values().stream().map(Served::governed).toList());
    before = lines();
  }

  private static Database open() {
    try {
      Path file = Files.createTempFile("tables", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      HikariConfig config = new HikariConfig();
      config.setJdbcUrl("jdbc:sqlite:" + file);
      return new JdbcDatabase(new HikariDataSource(config), null, null);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** As the recording does it: the values of what a field is computed from. */
  private static HostValues host(AtTable table) {
    return table.host().names().isEmpty()
        ? null
        : (rows, fields) -> {
          for (Map<String, Object> row : rows) {
            for (String field : fields) {
              List<Object> values = new ArrayList<>();
              for (Object input : (List<?>) object(table.type().layout().get("host")).get(field)) {
                values.add(Values.at(row, (String) input));
              }
              row.put(field, values);
            }
          }
        };
  }

  @Test
  void answersAsTheTypeScriptControllers() throws Exception {
    Map<String, List<String>> wrong = new TreeMap<>();
    int[] asked = new int[2];
    int n = 0;
    for (Object raw : (List<?>) golden.get("cases")) {
      Map<String, Object> one = object(raw);
      int at = n++;
      for (Object answer : (List<?>) one.get("answers")) {
        List<?> given = (List<?>) answer;
        asked[0]++;
        String difference = replay(one, given);
        if (difference != null) {
          asked[1]++;
          String kind = difference.substring(0, difference.indexOf('\n'));
          wrong
              .computeIfAbsent(kind, k -> new ArrayList<>())
              .add("case " + at + " " + difference.substring(kind.length() + 1));
        }
      }
    }
    if (System.getProperty("arbac.report") != null) {
      List<String> out = new ArrayList<>();
      wrong.forEach((kind, all) -> out.add("## " + all.size() + " " + kind + "\n" + String.join("\n", all)));
      Files.write(Path.of(System.getProperty("arbac.report")), out);
    }
    System.out.println(asked[0] + " requests, " + asked[1] + " differences");
    assertTrue(asked[0] > 5000);
    StringBuilder first = new StringBuilder();
    wrong.forEach((kind, all) -> first.append(all.size()).append(' ').append(kind).append('\n').append(all.get(0)).append('\n'));
    assertEquals("", first.toString());
  }

  private String replay(Map<String, Object> one, List<?> given) {
    String method = (String) given.get(1);
    String at = (String) given.get(2);
    String text = (String) ((List<?>) golden.get("texts")).get(((Number) given.get(5)).intValue());
    String expected = given.get(4) + " " + canonical(text);
    String[] got = new String[2];
    Runnable ask = () -> got[0] = answer(one, tables.get((String) given.get(0)), method, at, given.get(3));
    if (method.equals("GET")) {
      ask.run();
    } else {
      try {
        database.transaction(
            () -> {
              database.select(
                  new Sql("UPDATE sqlite_sequence SET seq = 1000 RETURNING name AS line", List.of()),
                  LINE);
              ask.run();
              if (got[0].charAt(0) == '2') {
                List<Object> now = lines();
                got[1] =
                    before.stream().filter(line -> !now.contains(line)).toList()
                        + "\n    "
                        + now.stream().filter(line -> !before.contains(line)).toList();
              }
              throw new Undo();
            });
      } catch (Undo e) {
        // (as meant)
      }
    }
    String did =
        given.size() > 6 ? ((List<?>) given.get(6)).get(0) + "\n    " + ((List<?>) given.get(6)).get(1) : null;
    boolean same = expected.equals(got[0]) && (did == null || did.equals(got[1]));
    return same || got[0] != null && Differences.meant(tables.get((String) given.get(0)).governed().table(), method, at, given.get(3), expected, got[0])
        ? null
        : head(expected) + (did != null && got[1] != null && !did.equals(got[1]) ? " (rows)" : "") + " -> " + head(got[0]) + " " + method + "\n"
            + given.get(0) + " " + method + " " + at + " " + AtJson.write(given.get(3))
            + "\n  expected " + expected + (did == null ? "" : "\n    " + did)
            + "\n  got      " + got[0] + (got[1] == null ? "" : "\n    " + got[1]);
  }

  /** The status and the code of an answer. */
  private static String head(String answer) {
    String status = answer.substring(0, 3);
    if (status.charAt(0) == '2') {
      return status;
    }
    Object body = AtJson.parse(answer.substring(4));
    return status + " " + (body instanceof Map<?, ?> map ? map.get("code") : "");
  }

  private String answer(
      Map<String, Object> one, Served served, String method, String at, Object body) {
    int mark = at.indexOf('?');
    String path = mark < 0 ? at : at.substring(0, mark);
    String query = mark < 0 ? null : at.substring(mark + 1);
    GovernedTable table = served.governed();
    Permissions<Map<String, Object>> permissions =
        new Permissions<>(
            new Arbac<>(Recorded.roles(one, "")), registry, Recorded.subject(one, ""));
    String action =
        switch (method) {
          case "POST" -> "insert";
          case "PUT" -> "replace";
          case "PATCH" -> "update";
          case "DELETE" -> path.isEmpty() || path.equals("/") ? "removeComposite" : "remove";
          default ->
              path.startsWith("/one/")
                  ? "getOne"
                  : path.equals("/one") ? "getOneComposite" : path.substring(1);
        };
    try {
      ReadRules reads = permissions.reads(table, action);
      WriteRules writes = method.equals("GET") ? null : permissions.writes(table, action);
      String id =
          path.lastIndexOf('/') < 0
              ? ""
              : URLDecoder.decode(
                  path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"),
                  StandardCharsets.UTF_8);
      TableReader reader = served.reader();
      Object out =
          switch (action) {
            case "meta" ->
                TableMeta.readByPost(
                    permissions.meta(
                        table,
                        TableMeta.whole(
                            table.table(), "/" + table.resource(), reads,
                            served.writer() == null ? Set.of() : EnumSet.allOf(WriteAction.class),
                            List.of(), paths::get, Meanings.NONE)));
            case "query" -> reader.query(query, reads);
            case "pages" -> reader.pages(query, reads);
            case "geo" -> reader.geo(query, reads, ActionRules.ALL);
            case "getOne" -> reader.one(id, query, reads);
            case "getOneComposite" -> reader.one(query, reads);
            case "insert" -> served.writer().insert(body, query, reads, writes);
            case "replace" -> served.writer().replace(body, reads, writes);
            case "update" -> served.writer().update(body, reads, writes);
            case "remove" -> served.writer().remove(id, reads, writes);
            default -> served.writer().removeByKey(query, reads, writes);
          };
      return (action.equals("insert") ? "201 " : "200 ") + canonical(AtJson.write(out));
    } catch (RequestException e) {
      return e.status() + " " + canonical(AtJson.write(e.body()));
    } catch (ValidationException e) {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("message", e.getMessage());
      out.put("statusCode", 400);
      out.put("errors", e.errors().stream().map(ValidationError::toMap).toList());
      out.put("error", "Bad Request");
      return "400 " + canonical(AtJson.write(out));
    } catch (DatabaseException | IllegalArgumentException e) {
      return "500 " + canonical(AtJson.write(Map.of("message", String.valueOf(e.getMessage()))));
    }
  }

  private static final List<AtColumn> LINE =
      List.of(
          new AtColumn(
              Map.of(
                  "path", "line", "column", "line", "design", "string", "sql", "TEXT", "node",
                  AtGraph.load(TableReader.class, "controls.json").type("controls.as", "OneControls")),
              SqliteDialect.INSTANCE,
              false,
              false));

  private List<Object> lines() {
    return database.select(new Sql((String) golden.get("dump"), List.of()), LINE).stream()
        .map(cells -> cells[0])
        .toList();
  }

  private static final Pattern DISTANCE = Pattern.compile("(?<=\"\\$distance\":)\\d+\\.\\d+");

  /** (the last digits of a distance are those of the operating system's sines) */
  private static String canonical(String text) {
    try {
      return DISTANCE
          .matcher(Values.canonical(AtJson.parse(text)))
          .replaceAll(
              found ->
                  new BigDecimal(found.group()).setScale(4, RoundingMode.HALF_UP).toPlainString());
    } catch (IllegalArgumentException e) {
      return text;
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
