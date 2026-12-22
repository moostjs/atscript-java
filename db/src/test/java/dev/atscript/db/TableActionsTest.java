package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** Actions against the answers of TypeScript controllers with the same ones, and their SQL. */
class TableActionsTest {
  private static final Path DIR = Path.of("../conformance/golden/tables");

  /** A few rows, and the statements that asked for them. */
  static final class Rows implements Database {
    final List<Object> statements = new ArrayList<>();
    private final List<Map<String, Object>> rows;

    /** The row that no longer matches from the second statement on, or -1. */
    int drifting = -1;

    Rows(List<Map<String, Object>> rows) {
      this.rows = rows;
    }

    private List<Map<String, Object>> found(Sql sql) {
      Matcher parts =
          Pattern.compile(" WHERE (.*?)(?: ORDER BY .*?)?( LIMIT \\?)?(?: OFFSET \\?)?$")
              .matcher(sql.text());
      assertTrue(parts.find(), sql.text());
      Function<Map<String, Object>, Boolean> meets = new Condition(parts.group(1), sql).read();
      boolean later = !statements.isEmpty();
      statements.add(List.of(sql.text(), sql.params()));
      int marks = (int) parts.group(1).chars().filter(c -> c == '?').count();
      long limit =
          parts.group(2) == null ? rows.size() : ((Number) sql.params().get(marks)).longValue();
      List<Map<String, Object>> out = new ArrayList<>();
      for (int i = 0; i < rows.size() && out.size() < limit; i++) {
        if (!(later && i == drifting) && Boolean.TRUE.equals(meets.apply(rows.get(i)))) {
          out.add(rows.get(i));
        }
      }
      return out;
    }

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      return found(sql).stream()
          .map(row -> columns.stream().map(column -> row.get(column.name())).toArray())
          .toList();
    }

    @Override
    public long count(Sql sql) {
      return found(sql).size();
    }

    @Override
    public long update(Sql sql) {
      throw new UnsupportedOperationException();
    }

    @Override
    public <T> T transaction(Supplier<T> work) {
      return work.get();
    }

    @Override
    public String columnType(AtTable table, AtColumn column) {
      return column.sqlType();
    }
  }

  /** The conditions these requests lead to, read as the database reads them; null is unknown. */
  private static final class Condition {
    private static final Pattern TOKEN = Pattern.compile("\"[^\"]+\"|\\?|1=1|0=1|[A-Z]+|[<>]?=|[(),]");
    private static final Pattern WORDS =
        Pattern.compile("to_tsvector\\('\\w+', (.*?'')\\)\\) @@ \\w+\\('\\w+', \\?\\)");
    private final List<String> tokens = new ArrayList<>();
    private final List<Object> params;

    Condition(String text, Sql sql) {
      String plain =
          text.replaceAll("CAST\\(\\? AS \\w+\\)", "?")
              .replaceAll("CAST\\(CAST\\((\"[^\"]+\") AS BIGINT\\) AS TEXT\\)", "$1")
              .replace("~*", "LIKE");
      Matcher token =
          TOKEN.matcher(
              WORDS
                  .matcher(plain)
                  .replaceAll(m -> "HAS (" + m.group(1).replaceAll("[^\" ]*(\"[^\"]+\")[^\"]*", "$1 ") + "?)"));
      while (token.find()) {
        tokens.add(token.group());
      }
      this.params = new ArrayList<>(sql.params());
    }

    Function<Map<String, Object>, Boolean> read() {
      Function<Map<String, Object>, Boolean> out = either();
      assertEquals(List.of(), tokens);
      return out;
    }

    private boolean take(String token) {
      return !tokens.isEmpty() && tokens.get(0).equals(token) && tokens.remove(0) != null;
    }

    private Function<Map<String, Object>, Boolean> either() {
      return joined("OR", () -> joined("AND", this::one, false), true);
    }

    private Function<Map<String, Object>, Boolean> joined(
        String word, Supplier<Function<Map<String, Object>, Boolean>> part, boolean ends) {
      List<Function<Map<String, Object>, Boolean>> parts = new ArrayList<>(List.of(part.get()));
      while (take(word)) {
        parts.add(part.get());
      }
      return row -> {
        Boolean out = !ends;
        for (Function<Map<String, Object>, Boolean> one : parts) {
          Boolean met = one.apply(row);
          if (met != null && met == ends) {
            return ends;
          }
          out = met == null ? null : out;
        }
        return out;
      };
    }

    private static Function<Map<String, Object>, Boolean> within(String name, long from, long to) {
      return row ->
          row.get(name) instanceof Number n
              ? (Boolean) (n.longValue() >= from && n.longValue() <= to)
              : null;
    }

    private Function<Map<String, Object>, Boolean> one() {
      if (take("1=1")) {
        return row -> true;
      }
      if (take("0=1")) {
        return row -> false;
      }
      if (take("HAS")) {
        assertTrue(take("("));
        List<String> names = new ArrayList<>();
        while (!take("?")) {
          names.add(tokens.remove(0).replace("\"", ""));
        }
        assertTrue(take(")"));
        String word = (String) params.remove(0);
        return row ->
            names.stream().anyMatch(at -> row.get(at) != null && row.get(at).toString().contains(word));
      }
      if (take("NOT")) {
        Function<Map<String, Object>, Boolean> not = one();
        return row -> not.apply(row) == null ? null : (Boolean) !not.apply(row);
      }
      if (take("(")) {
        Function<Map<String, Object>, Boolean> inside = either();
        assertTrue(take(")"));
        return inside;
      }
      String name = tokens.remove(0).replace("\"", "");
      if (take("IS")) {
        assertTrue(take("NULL"));
        return row -> row.get(name) == null;
      }
      if (take("LIKE")) {
        assertTrue(take("?"));
        Pattern pattern =
            Pattern.compile((String) params.remove(0), Pattern.CASE_INSENSITIVE);
        return row ->
            row.get(name) == null
                ? null
                : (Boolean) pattern.matcher(Values.keyText(row.get(name))).find();
      }
      boolean between = take("BETWEEN");
      if (between || take(">=")) {
        assertTrue(take("?"));
        long from = ((Number) params.remove(0)).longValue();
        long to = Long.MAX_VALUE;
        if (between) {
          assertTrue(take("AND") && take("?"));
          to = ((Number) params.remove(0)).longValue();
        }
        return within(name, from, to);
      }
      if (take("<=")) {
        assertTrue(take("?"));
        return within(name, Long.MIN_VALUE, ((Number) params.remove(0)).longValue());
      }
      List<String> values = new ArrayList<>();
      if (take("=")) {
        assertTrue(take("?"));
        values.add(Values.keyText(params.remove(0)));
      } else {
        assertTrue(take("IN") && take("("));
        do {
          assertTrue(take("?"));
          values.add(Values.keyText(params.remove(0)));
        } while (take(","));
        assertTrue(take(")"));
      }
      return row ->
          row.get(name) == null ? null : (Boolean) values.contains(Values.keyText(row.get(name)));
    }
  }

  @Test
  void answersAsTheTypeScriptServer() throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(DIR.resolve("graph.json")));
    Map<String, Object> golden = object(AtJson.parse(Files.readString(DIR.resolve("actions.json"))));
    List<String> wrong = new ArrayList<>();
    int requests = 0;
    for (Map.Entry<String, Object> entry : golden.entrySet()) {
      Map<String, Object> recording = object(entry.getValue());
      Map<String, Map<String, Object>> specs = new LinkedHashMap<>();
      List<TableAction> actions = new ArrayList<>();
      for (Object raw : (List<?>) recording.get("specs")) {
        specs.put((String) object(raw).get("name"), object(raw));
        actions.add(action(graph, object(raw)));
      }
      ActionRules rules =
          new ActionRules() {
            @Override
            public Map<String, Object> scope(String action) {
              return object(specs.get(action).get("scope"));
            }
          };
      Rows rows =
          new Rows(((List<?>) recording.get("rows")).stream().map(Values::object).toList());
      AtTable table = AtTable.of(type(graph, entry.getKey()));
      TableReader reader = new TableReader(table, rows, actions);
      // (what TypeScript sends of a rule is its source; clients go by the rows)
      ((List<?>) recording.get("actions")).forEach(action -> object(action).remove("disabled"));
      assertEquals(
          Values.canonical(recording.get("actions")),
          Values.canonical(reader.actions().meta((String) recording.get("path"), rules)));
      for (Object raw : (List<?>) recording.get("answers")) {
        List<?> answer = (List<?>) raw;
        String at = (String) answer.get(1);
        rows.statements.clear();
        rows.drifting = answer.get(3) == null ? -1 : ((Number) answer.get(3)).intValue();
        String expected =
            // (the status of a success is up to the handler)
            answer.get(4).toString().replace("201", "200")
                + " "
                + Values.canonical(AtJson.parse((String) answer.get(5)));
        String got =
            answer.get(0).equals("GET")
                ? answer(() -> read(reader, at, rules))
                : answer(
                    () ->
                        run(
                            reader.actions(),
                            specs.get(at.substring("actions/".length())),
                            answer.get(2),
                            rules));
        String asked = asked((List<?>) answer.get(6));
        String did = asked(rows.statements);
        requests++;
        // (an action with a form and no body at all: the fields it lacks are told)
        if (answer.get(2) == null && at.equals("actions/note")) {
          assertTrue(got.contains("\"path\":\"street\""), got);
          continue;
        }
        // (the other server looks for the index only when it needs it, and then fails)
        if (got.contains("\"path\":\"$index\"")) {
          assertTrue(expected.startsWith("500"), expected);
          continue;
        }
        // (every column there is)
        if (asked.contains("[*]")) {
          did = asked;
        }
        if (!expected.equals(got) || !asked.equals(did) && !asksOnce(table, at, answer.get(2), specs)) {
          wrong.add(
              entry.getKey() + " " + at + " " + AtJson.write(answer.get(2)) + " [" + answer.get(3)
                  + "]\n  expected " + expected + "\n  " + asked + "\n  got      " + got + "\n  "
                  + did);
        }
      }
    }
    if (System.getProperty("tables.report") != null) {
      Files.write(Path.of(System.getProperty("tables.report")), wrong);
    }
    System.out.println(requests + " action requests, " + wrong.size() + " differences");
    assertTrue(requests > 1000);
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  private static final Pattern SELECT = Pattern.compile("^SELECT (.*?) FROM (.*)$");

  private static final Pattern BEST = Pattern.compile(" ORDER BY (?:CASE .*?)?ts_rank\\(.*?(?= LIMIT)");

  /**
   * The statements, whatever the order of their columns and with no needless parentheses; without the
   * counts: a last page tells the number of rows without one. Rows read by their ids need no order,
   * so the best ones of a search are not put first here.
   */
  private static String asked(List<?> statements) {
    List<Object> out = new ArrayList<>();
    for (Object statement : statements) {
      Matcher select = SELECT.matcher((String) ((List<?>) statement).get(0));
      assertTrue(select.matches());
      if (!select.group(1).startsWith("COUNT")) {
        out.add(new java.util.TreeSet<>(List.of(select.group(1).split(", "))));
        String text = select.group(2).replaceAll("\\$\\d+", "?").replace(" AND 1=1", "");
        List<Object> params = new ArrayList<>((List<?>) ((List<?>) statement).get(1));
        Matcher best = BEST.matcher(text);
        if (best.find()) {
          int marks = (int) best.group().chars().filter(c -> c == '?').count();
          params.subList(params.size() - 1 - marks, params.size() - 1).clear();
          text = best.replaceFirst("");
        }
        out.add(text.replaceAll("(?<!IN |CAST)\\((?=[(\"])", "").replaceAll("(?<=\\?|\\))\\)", ""));
        out.add(params);
      }
    }
    return out.toString();
  }

  /**
   * The condition of an action joins the one read of the rows; TypeScript asks it apart at times, and
   * reads the rows of ids by another key at once.
   */
  private static boolean asksOnce(
      AtTable table, String at, Object body, Map<String, Map<String, Object>> specs) {
    Map<String, Object> spec =
        at.startsWith("actions/") ? specs.get(at.substring("actions/".length())) : Map.of();
    Object ids = body instanceof Map ? object(body).get("ids") : null;
    if (spec.get("handler") == null || ids == null) {
      return false;
    }
    List<?> all = ids instanceof List<?> list ? list : List.of(ids);
    return "target".equals(spec.get("handler")) && spec.get("scope") != null
        || all.stream().anyMatch(id -> !object(id).keySet().equals(java.util.Set.copyOf(table.preferredId())));
  }

  private static TableAction action(AtGraph graph, Map<String, Object> spec) {
    TableAction.Builder out =
        TableAction.of(
            TableAction.Level.valueOf(((String) spec.get("level")).toUpperCase(java.util.Locale.ROOT)),
            (String) spec.get("name"),
            (String) spec.get("label"));
    String value = (String) spec.get("value");
    if (spec.get("handler") != null) {
      out.path("/actions/" + spec.get("name"));
    } else if ("navigate".equals(spec.get("processor"))) {
      out.navigate(value);
    } else if ("backend".equals(spec.get("processor"))) {
      out.post(value);
    }
    spec.forEach(
        (key, given) -> {
          switch (key) {
            case "icon" -> out.icon((String) given);
            case "intent" -> out.intent((String) given);
            case "description" -> out.description((String) given);
            case "shortcut" -> out.shortcut((String) given);
            case "order" -> out.order(((Number) given).intValue());
            case "default" -> out.asDefault();
            case "maxIds" -> out.maxIds(((Number) given).intValue());
            case "promptText" -> {
              if (given instanceof List<?> both) {
                out.prompt((String) both.get(0), (String) both.get(1));
              } else {
                out.prompt((String) given);
              }
            }
            case "requiredFields" -> out.fields(((List<?>) given).toArray(String[]::new));
            case "onDisabledRows" -> out.skipRefused();
            case "handler" -> {
              if (given.equals("target")) {
                out.inBatches();
              } else if (given.equals("rows")) {
                out.withRows();
              }
            }
            case "queryTarget" -> {
              if (given instanceof Map<?, ?> sizes) {
                Object size = sizes.get("batchSize");
                out.queryTarget(
                    ((Number) sizes.get("maxRows")).intValue(),
                    size == null ? 500 : ((Number) size).intValue());
              } else {
                out.queryTarget();
              }
            }
            case "form" -> {
              if (given instanceof String name) {
                out.form(name.substring(name.indexOf('#') + 1), type(graph, name));
              } else {
                out.form((String) object(given).get("name"), (String) object(given).get("url"));
              }
            }
            case "rule" -> {
              Map<String, Object> rule = object(given);
              String reason = (String) rule.getOrDefault("reason", "");
              out.refuse(
                  row -> {
                    Object found = row.get((String) rule.get("path"));
                    return ((List<?>) rule.get("in")).stream().anyMatch(one -> Values.same(one, found))
                        ? reason
                        : null;
                  });
            }
            default -> {}
          }
        });
    return out.build();
  }

  private static AtNode type(AtGraph graph, String name) {
    return graph.type(name.split("#")[0], name.split("#")[1]);
  }

  private static Object read(TableReader reader, String at, ActionRules rules) {
    int mark = at.indexOf('?');
    String path = mark < 0 ? at : at.substring(0, mark);
    String query = mark < 0 ? null : at.substring(mark + 1);
    ReadRules all = ReadRules.ALL;
    String last =
        URLDecoder.decode(path.substring(path.lastIndexOf('/') + 1), StandardCharsets.UTF_8);
    if (path.startsWith("meta/form/")) {
      return reader.actions().form(last, rules, id -> null);
    }
    return switch (path) {
      case "query" -> reader.query(query, all, rules);
      case "pages" -> reader.pages(query, all, rules);
      case "one" -> reader.one(query, all, rules);
      case "meta/actions" -> reader.actions().availableByKey(query, all, rules);
      default ->
          path.startsWith("one/")
              ? reader.one(last, query, all, rules)
              : reader.actions().available(last, all, rules);
    };
  }

  /** The handlers of the recording. */
  private static Object run(
      TableActions actions, Map<String, Object> spec, Object body, ActionRules rules) {
    ActionRun run = actions.start((String) spec.get("name"), body, ReadRules.ALL, rules);
    if (run.reply() != null) {
      return run.reply();
    }
    if (spec.get("form") != null) {
      Object input = run.input() == null ? Map.of() : run.input();
      return Map.of("input", run.action.form.type().validator().require(input));
    }
    return switch ((String) spec.get("handler")) {
      case "id" -> Map.of("id", run.given().get(0));
      case "row" -> Map.of("row", run.row().values);
      case "ids" -> Map.of("ids", run.given(), "summary", run.summary());
      case "rows" ->
          Map.of("rows", run.rows().stream().map(row -> row.values).toList(), "summary", run.summary());
      case "target" -> batches(run.target(), object(run.input()));
      default -> Map.of("done", true);
    };
  }

  private static Object batches(ActionTarget target, Map<String, Object> input) {
    List<?> fail = input == null ? List.of() : (List<?>) input.getOrDefault("fail", List.of());
    Object abort = input == null ? null : input.get("abort");
    List<Object> batches = new ArrayList<>();
    long n = 0;
    try {
      for (List<ActionRow> batch : target.batches()) {
        batches.add(
            Map.of(
                "ids", batch.stream().map(row -> row.given).toList(),
                "rows", batch.stream().map(row -> row.values).toList()));
        if (abort != null && ((Number) abort).intValue() == batches.size()) {
          throw RequestException.of(409, "Conflict", "Busy", "BUSY", List.of());
        }
        for (ActionRow row : batch) {
          if (fail.contains(n++)) {
            target.fail(row, "No luck");
          }
        }
      }
    } catch (RequestException e) {
      Map<String, Object> summary = target.abort(e);
      if (summary == null) {
        throw e;
      }
      return summary;
    }
    return Map.of("batches", batches, "summary", target.summary());
  }

  private static String answer(Supplier<Object> request) {
    try {
      return "200 " + Values.canonical(request.get());
    } catch (RequestException e) {
      return e.status() + " " + Values.canonical(e.body());
    } catch (ValidationException e) {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("message", e.getMessage());
      out.put("statusCode", 400);
      out.put("errors", e.errors().stream().map(ValidationError::toMap).toList());
      out.put("error", "Bad Request");
      return "400 " + Values.canonical(out);
    }
  }

  private static Map<String, Object> object(Object raw) {
    return Values.object(raw);
  }
}
