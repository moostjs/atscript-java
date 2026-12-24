package dev.atscript.workflow;

import static dev.atscript.workflow.Recorded.map;
import static dev.atscript.workflow.Recorded.read;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.Translator;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.db.Translation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.sqlite.SQLiteDataSource;

/** Random workflows answer random requests as those of {@code @atscript/moost-wf} do. */
class WorkflowTriggerTest {
  record Row(Map<String, Object> toMap) implements AtModel {}

  private static final AtType<Row> ROWS =
      new AtType<>(Row.class, Recorded.GRAPH.type("forms.as", "StateRow"), row -> new Row(map(row)));

  /** The tokens of both sides by the order they were met in. */
  private final Map<String, String> ours = new HashMap<>();

  private final Map<String, String> names = new HashMap<>();
  private WorkflowTexts texts = WorkflowTexts.PLAIN;
  private final List<Object> mails = new ArrayList<>();

  private String met(String token) {
    return names.computeIfAbsent(
        token,
        one -> {
          String name = "$" + names.size() + "." + one.substring(0, one.indexOf('.'));
          ours.put(name, one);
          return name;
        });
  }

  /** Puts the values of a map in order: which one comes first means nothing. */
  private Object plain(Object value) {
    if (value instanceof String text) {
      return names.getOrDefault(text, text);
    }
    if (value instanceof List<?> list) {
      return list.stream().map(this::plain).toList();
    }
    if (value instanceof Map<?, ?> object) {
      Map<String, Object> out = new TreeMap<>();
      object.forEach((key, item) -> out.put((String) key, plain(item)));
      return out;
    }
    return value;
  }

  private Object real(Object value) {
    if (value instanceof String text) {
      return ours.getOrDefault(text, text);
    }
    if (value instanceof List<?> list) {
      return new ArrayList<>(list.stream().map(this::real).toList());
    }
    if (value instanceof Map<?, ?> object) {
      Map<String, Object> out = new LinkedHashMap<>();
      object.forEach((key, item) -> out.put((String) key, real(item)));
      return out;
    }
    return value;
  }

  private static String[] list(Object ids) {
    return ids == null ? new String[0] : ((List<?>) ids).toArray(new String[0]);
  }

  private Map<String, WorkflowTrigger> triggers(Map<String, Object> data, JdbcDatabase database) {
    Workflows workflows = Recorded.workflows(data);
    Duration hour = Duration.ofHours(1);
    Map<String, WorkflowTrigger> out = new HashMap<>();
    map(data.get("triggers"))
        .forEach(
            (name, value) -> {
              Map<String, Object> set = map(value);
              WorkflowTrigger.Builder trigger =
                  WorkflowTrigger.of(workflows)
                      .states("sealed", new SealedStates((String) data.get("secret"), hour))
                      .states("held", new HeldStates(new TableStates(ROWS, database, () -> "ann"), hour))
                      .startIn(flow -> (String) set.get("default"))
                      .startOnly(list(set.get("startOnly")))
                      .resumeOnly(list(set.get("resumeOnly")))
                      .block(list(set.get("block")))
                      .outlet(Outlet.email(mail -> mails.add(told(mail))))
                      .outlet(new Pager())
                      .texts(() -> texts)
                      .context(
                          (flow, body) ->
                              body.containsKey("seed") ? Map.of("note", body.get("seed")) : null);
              if (set.get("allow") != null) {
                trigger.allow(list(set.get("allow")));
              }
              if (set.get("cookie") != null) {
                trigger.tokenCookie(false);
              }
              if (set.get("restore") != null) {
                trigger.restoreAfter(
                    e -> !(e instanceof Recorded.Failure failure && failure.status == 400),
                    ((Number) set.get("restore")).intValue());
              }
              out.put(name, trigger.build());
            });
    return out;
  }

  private static Map<String, Object> told(Outlet.Mail mail) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("target", mail.target());
    out.put("template", mail.template());
    out.put("context", mail.context());
    out.put("token", mail.token());
    return out;
  }

  private static final class Pager implements Outlet {
    @Override
    public String name() {
      return "pager";
    }

    @Override
    public boolean elsewhere() {
      return false;
    }

    @Override
    public Object tell(Pause pause, String token) {
      return null;
    }
  }

  private static String cookie(WorkflowCookie cookie) {
    TreeSet<String> out = new TreeSet<>(List.of("Path=" + cookie.path(), "SameSite=" + cookie.sameSite()));
    if (cookie.httpOnly()) {
      out.add("HttpOnly");
    }
    if (cookie.maxAge() != null) {
      out.add("Max-Age=" + cookie.maxAge().toSeconds());
      out.add("Expires=Thu, 01 Jan 1970 00:00:00 GMT");
    }
    return cookie.name() + "=" + cookie.value() + " " + out;
  }

  @Test
  void answersAsTheTypeScriptLibrary() throws Exception {
    Path file = Files.createTempFile("states", ".db");
    file.toFile().deleteOnExit();
    Files.copy(Recorded.DIR.resolve("states.db"), file, StandardCopyOption.REPLACE_EXISTING);
    SQLiteDataSource source = new SQLiteDataSource();
    source.setUrl("jdbc:sqlite:" + file);
    JdbcDatabase database = new JdbcDatabase(source);
    Map<String, WorkflowTrigger> triggers = triggers(map(AtJson.parse(read("workflows.json"))), database);
    Map<String, String> german = new HashMap<>();
    map(AtJson.parse(read("texts.json"))).forEach((id, text) -> german.put(id, (String) text));
    Translator translator = Translator.of("en", Map.of("de", german));
    Map<String, Translation> languages =
        Map.of("", new Translation(translator, "en"), "de", new Translation(translator, "de"));
    Map<String, WorkflowTexts> spoken = new HashMap<>();
    languages.forEach((name, language) -> spoken.put(name, WorkflowTexts.of(language)));

    List<String> differences = new ArrayList<>();
    List<?> requests = (List<?>) AtJson.parse(read("requests.json"));
    List<?> payloads = (List<?>) AtJson.parse(read("payloads.json"));
    for (Object one : requests) {
      List<?> request = (List<?>) one;
      texts = spoken.get(request.get(1));
      Translation language = languages.get(request.get(1));
      Map<String, Object> query = map(real(request.get(2)));
      Map<String, Object> body = map(real(request.get(3)));
      String cookie = (String) real(request.get(4));
      mails.clear();
      int status = 201;
      Object answer;
      List<String> cookies = new ArrayList<>();
      try {
        WorkflowAnswer got =
            triggers
                .get(request.get(0))
                .handle(
                    new WorkflowRequest(
                        body,
                        name -> (String) query.get(name),
                        name -> name.equals("wfs") ? cookie : null));
        answer = got.body();
        got.cookies().forEach(set -> cookies.add(cookie(set)));
      } catch (RequestException e) {
        status = e.status();
        answer = language.error(e.body());
      } catch (Recorded.Failure e) {
        status = e.status;
        answer =
            language.error(
                Map.of("statusCode", e.status, "message", e.getMessage(), "error", reason(e.status)));
      } catch (IllegalStateException e) {
        // (a loop that does not end; its text is for who wrote it)
        assertTrue(e.getMessage().startsWith("The loop at "), e.getMessage());
        // («…» around a text in German)
        if (!String.valueOf(map(request.get(6)).get("message")).matches("«?The loop at (?s:.*)")) {
          differences.add(AtJson.write(request) + "\n  got      " + e.getMessage());
        }
        continue;
      }
      if (answer instanceof Map<?, ?> map && map.get("wfs") instanceof String token) {
        met(token);
      }
      mails.forEach(mail -> met((String) map(mail).get("token")));
      for (int i = 0; i < cookies.size(); i++) {
        String set = cookies.get(i);
        String token = set.substring(4, set.indexOf(' '));
        cookies.set(i, "wfs=" + (token.isEmpty() ? "" : met(token)) + set.substring(set.indexOf(' ')));
      }
      if (request.get(6) instanceof Map<?, ?> told && told.containsKey("inputRequired")) {
        Map<String, Object> asked = map(told.get("inputRequired"));
        asked.put("payload", payloads.get(((Number) asked.get("payload")).intValue()));
      }
      String got = status + " " + AtJson.write(plain(answer)) + cookies + AtJson.write(plain(mails));
      String expected =
          request.get(5)
              + " "
              + AtJson.write(plain(request.get(6)))
              + ((List<?>) request.get(7)).stream().map(set -> sorted((String) set)).toList()
              + AtJson.write(plain(request.get(8)));
      if (!expected.equals(got)) {
        differences.add(
            AtJson.write(request.subList(0, 5)) + "\n  expected " + expected + "\n  got      " + got);
      }
    }
    assertTrue(requests.size() > 1000);
    assertEquals(
        "0 differ\n",
        differences.size()
            + " differ\n"
            + String.join("\n", differences.subList(0, Math.min(6, differences.size()))));
    assertEquals(rows((List<?>) AtJson.parse(read("rows.json"))), rows(database));
  }

  private static String reason(int status) {
    return switch (status) {
      case 400 -> "Bad Request";
      case 409 -> "Conflict";
      default -> "Internal Server Error";
    };
  }

  private static String sorted(String cookie) {
    String[] parts = cookie.split("; ");
    return parts[0] + " " + new TreeSet<>(List.of(parts).subList(1, parts.length));
  }

  private String rows(List<?> recorded) {
    StringBuilder out = new StringBuilder();
    for (Object one : recorded) {
      Map<String, Object> row = map(one);
      // (what each side notes for itself)
      map(map(row.get("state")).get("meta")).keySet().removeIf(name -> name.startsWith("__wf"));
      row.put("schemaId", Workflows.plain((String) row.get("schemaId")));
      row.values().removeIf(value -> value == null);
      out.append(AtJson.write(plain(row))).append('\n');
    }
    return out.toString();
  }

  private String rows(JdbcDatabase database) {
    List<Object> out = new ArrayList<>();
    for (Row row :
        Rows.of(ROWS, database).find(Map.of(), Take.ALL.by("id"))) {
      Map<String, Object> values = new LinkedHashMap<>(row.toMap());
      long over = ((Number) values.remove("expiresAt")).longValue();
      long updated = ((Number) values.remove("updatedAt")).longValue();
      long created = ((Number) values.remove("createdAt")).longValue();
      values.remove("handle");
      values.put("times", List.of(over > System.currentTimeMillis(), updated >= created));
      out.add(values);
    }
    return rows(out);
  }
}
