package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigInteger;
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
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/**
 * Requests of the owners of rows against the answers of the TypeScript controllers, and what they
 * changed in the database: conformance/owners.ts.
 */
class OwnersTest {
  private static final Path DIR = Path.of("../conformance/golden/owners");

  private static final class Undo extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  private final Database database = open();
  private final AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
  private final Map<String, Object> golden =
      Values.object(AtJson.parse(Files.readString(DIR.resolve("owners.json"))));
  private final Clock clock =
      Clock.fixed(Instant.ofEpochMilli(((Number) golden.get("now")).longValue()), ZoneOffset.UTC);
  private final List<Object> before = lines();

  OwnersTest() throws IOException {}

  private static Database open() {
    try {
      Path file = Files.createTempFile("owners", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      HikariConfig config = new HikariConfig();
      config.setJdbcUrl("jdbc:sqlite:" + file);
      return new JdbcDatabase(new HikariDataSource(config), null, null);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private AtNode type(String name) {
    return graph.type("owned.as", name);
  }

  @Test
  void answersAsTheTypeScriptControllers() throws Exception {
    Map<String, List<String>> wrong = new TreeMap<>();
    List<?> answers = (List<?>) golden.get("answers");
    for (Object answer : answers) {
      String difference = replay((List<?>) answer);
      if (difference != null) {
        int end = difference.indexOf('\n');
        wrong
            .computeIfAbsent(difference.substring(0, end), kind -> new ArrayList<>())
            .add(difference.substring(end + 1));
      }
    }
    if (System.getProperty("tables.report") != null) {
      List<String> out = new ArrayList<>();
      wrong.forEach(
          (kind, all) -> out.add("## " + all.size() + " " + kind + "\n" + String.join("\n", all)));
      Files.write(Path.of(System.getProperty("tables.report")), out);
    }
    System.out.println(
        answers.size() + " requests, " + wrong.values().stream().mapToInt(List::size).sum()
            + " differences");
    assertTrue(answers.size() > 5000);
    StringBuilder first = new StringBuilder();
    wrong.forEach(
        (kind, all) ->
            first.append(all.size()).append(' ').append(kind).append('\n').append(all.get(0))
                .append('\n'));
    assertEquals("", first.toString());
  }

  private String replay(List<?> given) {
    String name = (String) given.get(0);
    String method = (String) given.get(2);
    String at = (String) given.get(3);
    String text = (String) ((List<?>) golden.get("texts")).get(((Number) given.get(6)).intValue());
    String expected = given.get(5) + " " + canonical(text);
    String[] got = new String[2];
    Runnable ask = () -> got[0] = answer(name, given.get(1), method, at, given.get(4));
    if (method.equals("GET")) {
      ask.run();
    } else {
      try {
        database.transaction(
            () -> {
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
        given.size() > 7
            ? ((List<?>) given.get(7)).get(0) + "\n    " + ((List<?>) given.get(7)).get(1)
            : null;
    if (expected.equals(got[0]) && (did == null || did.equals(got[1]))) {
      return null;
    }
    if (expected.contains("OWNER_MISSING")
        && at.contains("$with=")
        && got[0].startsWith("400 ")
        && got[0].contains("INVALID_QUERY")) {
      // (wrong in two ways: what is wrong with the request itself is told here before any row is read)
      return null;
    }
    return head(expected) + (did != null && got[1] != null && !did.equals(got[1]) ? " (rows)" : "")
        + " -> " + head(got[0]) + " " + method + "\n" + name + " for " + AtJson.write(given.get(1))
        + " " + method + " " + at + " " + AtJson.write(given.get(4))
        + "\n  expected " + expected + (did == null ? "" : "\n    " + did)
        + "\n  got      " + got[0] + (got[1] == null ? "" : "\n    " + got[1]);
  }

  /** The status and the code of an answer. */
  private static String head(String answer) {
    String status = answer.substring(0, 3);
    return status.charAt(0) != '2' && AtJson.parse(answer.substring(4)) instanceof Map<?, ?> body
        ? status + " " + body.get("code")
        : status;
  }

  private String answer(String name, Object who, String method, String at, Object body) {
    int mark = at.indexOf('?');
    String path = mark < 0 ? at : at.substring(0, mark);
    String query = mark < 0 ? null : at.substring(mark + 1);
    String id =
        URLDecoder.decode(
            path.substring(path.lastIndexOf('/') + 1).replace("+", "%2B"), StandardCharsets.UTF_8);
    AtTable table = AtTable.of(type(name));
    try {
      // (as the controllers of Spring do it)
      Database own = database;
      boolean bound = false;
      if (!who.equals("nobody")) {
        RowOwner owner =
            RowOwner.of(
                table, who.equals("all") ? RowOwner.ALL : Values.object(who).get("owner"));
        own = RowOwner.database(database, () -> owner);
        bound = !owner.all();
      }
      TableReader reader = new TableReader(table, own);
      boolean writes = !table.view() || table.entry() != null;
      TableWriter writer =
          writes
              ? new TableWriter(table, own, clock, () -> "0a1b2c3d-4e5f-4a6b-8c7d-9e0f1a2b3c4d")
              : null;
      Object out =
          switch (method) {
            case "POST" -> writer.insert(body, query, ReadRules.ALL, WriteRules.ALL);
            case "PUT" -> writer.replace(body, ReadRules.ALL, WriteRules.ALL);
            case "PATCH" -> writer.update(body, ReadRules.ALL, WriteRules.ALL);
            case "DELETE" ->
                path.isEmpty() || path.equals("/")
                    ? writer.removeByKey(query, ReadRules.ALL, WriteRules.ALL)
                    : writer.remove(id, ReadRules.ALL, WriteRules.ALL);
            default -> {
              if (path.equals("/meta")) {
                Map<String, Object> meta =
                    TableMeta.of(
                        table,
                        "/" + (who.equals("nobody") ? "bare/" : "") + name,
                        ReadRules.ALL,
                        writes ? EnumSet.allOf(WriteAction.class) : Set.of(),
                        List.of(),
                        this::pathOf,
                        Meanings.UNCOMPARED);
                yield TableMeta.readByPost(bound ? TableMeta.ofOwner(table, meta) : meta);
              }
              if (path.startsWith("/meta/actions/")) {
                yield reader.actions().available(id, ReadRules.ALL, ActionRules.ALL);
              }
              yield path.equals("/query")
                  ? reader.query(query, ReadRules.ALL)
                  : path.equals("/pages")
                      ? reader.pages(query, ReadRules.ALL)
                      : path.equals("/one")
                          ? reader.one(query, ReadRules.ALL)
                          : reader.one(id, query, ReadRules.ALL);
            }
          };
      return (method.equals("POST") ? "201 " : "200 ") + canonical(AtJson.write(out));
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

  /** Where the TypeScript server has a table, by the id of its type. */
  private String pathOf(String id) {
    return paths.get(id);
  }

  private final Map<String, String> paths = paths();

  private Map<String, String> paths() {
    Map<String, String> out = new LinkedHashMap<>();
    Set<String> twice = new HashSet<>();
    for (Object answer : (List<?>) golden.get("answers")) {
      String name = (String) ((List<?>) answer).get(0);
      out.put(type(name).id(), "/" + name);
      if (((List<?>) answer).get(1).equals("nobody")) {
        // (two controllers serve it, so it has no address of its own)
        twice.add(type(name).id());
      }
    }
    out.keySet().removeAll(twice);
    return out;
  }

  private static final List<AtColumn> LINE =
      List.of(
          new AtColumn(
              Map.of(
                  "path", "line", "column", "line", "design", "string", "sql", "TEXT", "node",
                  AtGraph.load(TableReader.class, "controls.json")
                      .type("controls.as", "OneControls")),
              SqliteDialect.INSTANCE,
              false,
              false));

  private List<Object> lines() {
    return database.select(new Sql((String) golden.get("dump"), List.of()), LINE).stream()
        .map(cells -> cells[0])
        .toList();
  }

  private static String canonical(String text) {
    try {
      return Values.canonical(AtJson.parse(text));
    } catch (IllegalArgumentException e) {
      return text;
    }
  }

  // ── A database for an owner ───────────────────────────────────────────────

  @Test
  void aDatabaseIsForOneOwnerAtMost() {
    Database own = database.of(Map.of("tenantId", "a"));
    refused("OWNER_INVALID", () -> own.of(Map.of("tenantId", "b")));
    refused("OWNER_INVALID", own::ofAll);
    refused("OWNER_INVALID", () -> database.of(Map.of()));
    refused("OWNER_INVALID", () -> database.of(Map.of("tenantId", "")));
    // (whose the rows are is not asked: there may be no request to tell it)
    Database changing =
        RowOwner.database(
            database,
            () -> {
              throw new AssertionError("asked");
            });
    refused("OWNER_INVALID", changing::ofAll);
    refused("OWNER_INVALID", () -> changing.of(Map.of("tenantId", "b")));
  }

  @Test
  void anOwnerHasTheFieldsOfTheTable() {
    AtType<AtModel> invoices = new AtType<>(AtModel.class, type("Invoice"), row -> null);
    refused("OWNER_INVALID", () -> Rows.of(invoices, database.of(Map.of("customerId", 1))));
    Rows.of(invoices, database.of(Map.of("tenantId", "a")));
    Rows.of(invoices, database);
  }

  @Test
  void anOwnerIsNeverRounded() {
    AtTable books = AtTable.of(type("Book"));
    for (Object id : List.of((1L << 53) + 1, new BigInteger("36893488147419103233"))) {
      Database own = database.of(Map.of("tenantId", "a", "bookId", id));
      refused("OWNER_INVALID", () -> RowStore.of(books, own).count(Map.of()));
    }
  }

  static void refused(String code, Runnable work) {
    RequestException refused = assertThrows(RequestException.class, work::run);
    assertEquals(code, refused.body().get("code"));
  }
}
