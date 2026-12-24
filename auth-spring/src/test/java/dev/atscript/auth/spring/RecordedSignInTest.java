package dev.atscript.auth.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.Translator;
import dev.atscript.auth.Lockout;
import dev.atscript.auth.PasswordHashes;
import dev.atscript.auth.PasswordRule;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.Totp;
import dev.atscript.auth.UserException;
import dev.atscript.auth.Users;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.TableStates;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

/** Random sign-ins come out as with {@code @aooth/auth-moost}: conformance/signin.ts has recorded them. */
class RecordedSignInTest {
  private static final Path DIR =
      Path.of(System.getProperty("signin.dir", "../conformance/golden/signin"));
  private static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));
  private static final Map<String, Object> CASES = map(AtJson.parse(read("cases.json")));

  private static final Clock CLOCK =
      new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return this;
        }

        @Override
        public Instant instant() {
          return Instant.ofEpochMilli(now);
        }
      };

  private static volatile long now;
  private static volatile Map<String, Object> policy;
  private static final List<Object> EVENTS = new ArrayList<>();

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  private static int number(Object value) {
    return ((Number) value).intValue();
  }

  private static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  record Row(Map<String, Object> toMap) implements AtModel {}

  private static AtType<Row> type(String name) {
    return new AtType<>(Row.class, GRAPH.type("signin.as", name), row -> new Row(map(row)));
  }

  // ── The app ───────────────────────────────────────────────────────────────

  @EnableAutoConfiguration
  @Import({Auth.class, SignIn.class})
  static class App {
    private final Map<String, Object> set =
        map(((List<?>) CASES.get("settings")).get(Integer.getInteger("signin.set")));

    @Bean
    DataSource database() {
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + System.getProperty("signin.file") + "?foreign_keys=true&transaction_mode=IMMEDIATE&synchronous=OFF&journal_mode=MEMORY")
          .build();
    }

    @Bean
    Users<Row> users(Database database) {
      int length = number(set.get("minLength"));
      return Users.of(type("AppUser"), database)
          .hashes(PasswordHashes.DEFAULT.withWork(16, 1, 1))
          .rules(
              length == 0
                  ? new PasswordRule[0]
                  : new PasswordRule[] {PasswordRule.minLength(length), PasswordRule.digits(1)})
          .history(1)
          .maxAge(Duration.ofMillis(number(set.get("maxAge"))))
          .lockout(
              new Lockout(number(set.get("attempts")), Duration.ofMillis(number(set.get("time")))))
          .deviceSecret((String) CASES.get("secret"))
          .clock(CLOCK)
          .build();
    }

    @Bean
    Sessions sessions(Database database) {
      return Sessions.in(new TableSessions(type("AppSession"), database, CLOCK))
          .accessTime(Duration.ofMinutes(15))
          .refresh(Refresh.sliding(Duration.ofDays(1)))
          .clock(CLOCK)
          .build();
    }

    @Bean
    HeldStates states(Database database) {
      return new HeldStates(new TableStates(type("AppState"), database), Duration.ofHours(1));
    }

    @Bean
    Translator translator() {
      Map<String, String> german = new HashMap<>();
      map(CASES.get("dictionary")).forEach((id, text) -> german.put(id, (String) text));
      return Translator.of("en", Map.of("de", german));
    }
  }

  @RestController
  @RequestMapping("/auth")
  static class Auth extends AtAuthController {}

  static class SignIn extends AtSignIn<Row> {
    private static boolean is(String name) {
      return Boolean.TRUE.equals(policy.get(name));
    }

    private static String text(String name) {
      return (String) policy.get(name);
    }

    @SuppressWarnings("unchecked")
    private static List<String> texts(String name) {
      return (List<String>) policy.get(name);
    }

    @Override
    protected void deliver(SignInMessage message) {
      EVENTS.add(
          Arrays.asList(
              "message", message.kind().name(), message.method(), message.recipient(), message.code(),
              message.expiresIn() == null ? null : message.expiresIn().toMillis()));
    }

    @Override
    protected void afterLogin(SignInState state) {
      EVENTS.add(List.of("afterLogin", state.userId()));
    }

    @Override
    protected void afterPasswordChanged(SignInState state) {
      EVENTS.add(List.of("afterPasswordChanged", state.userId()));
    }

    @Override
    protected void afterFactorsChanged(SignInState state) {
      EVENTS.add(List.of("afterFactorsChanged", state.userId()));
    }

    @Override
    protected Alternatives alternatives(SignInState state) {
      return new Alternatives(text("recoveryUrl"), text("signupUrl"));
    }

    @Override
    protected Factors factors(SignInState state) {
      return new Factors(Factors.Need.valueOf(text("need")), texts("methods"));
    }

    @Override
    protected List<String> fixedFactors(SignInState state) {
      return texts("fixed");
    }

    @Override
    protected TrustDevices trust(SignInState state) {
      return TrustDevices.valueOf(text("trust"));
    }

    @Override
    protected boolean needsEmail(SignInState state) {
      return is("needsEmail");
    }

    @Override
    protected boolean needsPhone(SignInState state) {
      return is("needsPhone");
    }

    @Override
    protected String addressOf(SignInState state, String method) {
      return (String) map(policy.get("addresses")).get(method);
    }

    @Override
    protected boolean isKnown(SignInState state, String method, String address) {
      return is("known");
    }

    @Override
    protected String fieldFor(SignInState state, String method) {
      return (String) map(policy.get("fields")).get(method);
    }

    @Override
    protected String stepUp(SignInState state) {
      return text("stepUp");
    }

    @Override
    protected String disclosure(SignInState state, String method) {
      return text("disclosure") == null ? super.disclosure(state, method) : text("disclosure");
    }

    @Override
    protected void saveDisclosure(SignInState state, String method, String address, String text) {
      EVENTS.add(List.of("disclosure", state.userId(), method, address, text));
    }

    @Override
    protected List<Consent> consents(SignInState state) {
      return ((List<?>) policy.get("consents"))
          .stream()
              .map(
                  one ->
                      new Consent(
                          (String) map(one).get("id"),
                          (String) map(one).get("text"),
                          (String) map(one).get("required"),
                          (String) map(one).get("version")))
              .toList();
    }

    @Override
    protected void save(SignInState state, List<Consent.Answer> answers) {
      List<Object> all = new ArrayList<>();
      for (Consent.Answer one : answers) {
        Map<String, Object> out = new HashMap<>();
        out.put("id", one.id());
        out.put("accepted", one.accepted());
        out.put("version", one.version());
        out.put("at", one.at());
        all.add(out);
      }
      EVENTS.add(List.of("consents", state.userId(), all));
    }

    @Override
    protected SessionLimit sessionLimit(SignInState state) {
      return policy.get("limit") instanceof Map<?, ?> limit
          ? new SessionLimit(number(limit.get("most")), Boolean.TRUE.equals(limit.get("refuses")))
          : null;
    }

    @Override
    protected boolean tellsNewDevice(SignInState state) {
      return is("tellsNew");
    }

    @Override
    protected String goesTo(SignInState state) {
      return text("goesTo");
    }

    @Override
    protected boolean asksBeforeSending(SignInState state) {
      return is("asksFirst");
    }

    @Override
    protected boolean endsOtherSessions(SignInState state) {
      return is("endsOthers");
    }
  }

  // ── The requests ──────────────────────────────────────────────────────────

  private static final Pattern MADE_UP = Pattern.compile("@(code|wrong|totp)([^:]*)(?::(.*))?");
  private static final Pattern REST =
      Pattern.compile("\\$scrypt\\$.*|[0-9a-f]{64}\\.[0-9a-f]{64}");
  private static final List<String> ATTRIBUTES =
      List.of("max-age", "path", "samesite", "secure", "httponly", "domain");

  private final Map<String, String> names = new HashMap<>();
  private final Map<String, String> values = new HashMap<>();
  private final Map<String, Integer> counts = new HashMap<>();
  private final List<String> codes = new ArrayList<>();
  private final List<String> payloads = new ArrayList<>();
  private final List<String> differences = new ArrayList<>();

  private String met(String value, String kind) {
    return names.computeIfAbsent(
        value,
        one -> {
          String name = "@" + kind + counts.merge(kind, 1, Integer::sum);
          values.put(name, value);
          return name;
        });
  }

  private Object named(Object value, String key) {
    if (value instanceof String text && !text.isEmpty()) {
      return switch (key) {
        case "wfs" -> met(text, "state");
        case "secret" -> met(text, "secret");
        case "uri" ->
            Pattern.compile("secret=([A-Z2-7]+)")
                .matcher(text)
                .replaceAll(
                    (MatchResult one) ->
                        Matcher.quoteReplacement("secret=" + met(one.group(1), "secret")));
        default -> names.getOrDefault(text, REST.matcher(text).matches() ? "#" : text);
      };
    }
    if (value instanceof List<?> list) {
      return list.stream().map(one -> named(one, "")).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>();
      new TreeMap<>(map)
          .forEach(
              (name, item) -> {
                if (item != null) {
                  out.put((String) name, named(item, (String) name));
                }
              });
      return out;
    }
    return value;
  }

  private Object real(Object value) {
    if (value instanceof String text) {
      Matcher made = MADE_UP.matcher(text);
      if (!made.matches()) {
        return values.getOrDefault(text, text);
      }
      return switch (made.group(1)) {
        case "code" -> codes.get(Integer.parseInt(made.group(2)));
        case "wrong" ->
            String.format(
                Locale.ROOT,
                "%06d",
                (Integer.parseInt(codes.get(Integer.parseInt(made.group(2)))) + 1) % 1_000_000);
        default ->
            Totp.code(
                values.get("@" + made.group(2)),
                Clock.fixed(
                    Instant.ofEpochMilli(now + Long.parseLong(made.group(3))), ZoneOffset.UTC));
      };
    }
    if (value instanceof List<?> list) {
      return list.stream().map(this::real).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>();
      map.forEach((name, item) -> out.put((String) name, real(item)));
      return out;
    }
    return value;
  }

  private static Object sorted(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(RecordedSignInTest::sorted).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new TreeMap<>();
      map.forEach(
          (name, item) -> {
            if (item != null) {
              out.put((String) name, sorted(item));
            }
          });
      return out;
    }
    return value;
  }

  private void compare(int step, String what, Object expected, Object got) {
    String theirs = AtJson.write(expected == null ? null : sorted(expected));
    String ours = AtJson.write(named(got, ""));
    if (!theirs.equals(ours)) {
      int same = 0;
      while (same < Math.min(theirs.length(), ours.length()) && theirs.charAt(same) == ours.charAt(same)) {
        same++;
      }
      int from = Math.max(0, same - 80);
      differences.add(
          step + " " + what
              + "\n  expected " + theirs.substring(from, Math.min(theirs.length(), same + 300))
              + "\n  got      " + ours.substring(from, Math.min(ours.length(), same + 300)));
    }
  }

  /** The app of one of the settings. */
  private record Running(
      ConfigurableApplicationContext context, MockMvc web, Users<Row> users, Rows<Row> rows) {}

  @SuppressWarnings("unchecked")
  private static Running start(int set) {
    Map<String, Object> settings = map(((List<?>) CASES.get("settings")).get(set));
    Map<String, Object> codes = map(CASES.get("codes"));
    System.setProperty("signin.set", String.valueOf(set));
    List<String> properties =
        new ArrayList<>(
            List.of(
                "server.port=0",
                "spring.main.banner-mode=off",
                "logging.level.root=warn",
                "atscript.workflow.secret=" + "0123456789abcdef".repeat(4),
                "atscript.auth.issuer=" + settings.get("issuer"),
                "atscript.auth.lockouts=" + settings.get("lockouts"),
                "atscript.auth.codes.attempts=" + codes.get("attempts"),
                "atscript.auth.codes.wrong=" + codes.get("wrong"),
                "atscript.auth.codes.wrong-overall=" + codes.get("wrongOverall"),
                "atscript.auth.codes.sent=" + codes.get("sent"),
                "atscript.auth.codes.sent-to-user=100000"));
    if (settings.get("minAge") != null) {
      properties.add("atscript.auth.password-min-age=" + settings.get("minAge") + "ms");
    }
    ConfigurableApplicationContext context =
        new SpringApplicationBuilder(App.class).properties(properties.toArray(new String[0])).run();
    MockMvc web =
        MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
            .build();
    return new Running(
        context,
        web,
        (Users<Row>) context.getBean(Users.class),
        Rows.of(type("AppUser"), context.getBean(Database.class)));
  }

  @Test
  void signingInIsAsInTheTypeScriptLibrary() throws Exception {
    // (one database for all: users of one app are in the way of those of another there as well)
    Path file = Files.createTempFile("signin", ".db");
    file.toFile().deleteOnExit();
    Files.copy(DIR.resolve("empty.db"), file, StandardCopyOption.REPLACE_EXISTING);
    System.setProperty("signin.file", file.toString());
    List<Running> apps = new ArrayList<>();
    for (int i = 0; i < ((List<?>) CASES.get("settings")).size(); i++) {
      apps.add(start(i));
    }
    try {
      ((List<?>) AtJson.parse(read("payloads.json"))).forEach(one -> payloads.add(AtJson.write(sorted(one))));
      List<?> steps = (List<?>) AtJson.parse(read("steps.json"));
      List<?> cases = (List<?>) CASES.get("cases");
      int current = -1;
      Running app = null;
      Map<String, String> jar = new LinkedHashMap<>();
      Object row = null;
      int before = 0;
      for (int i = 0; i < steps.size(); i++) {
        List<?> step = (List<?>) steps.get(i);
        now = ((Number) step.get(0)).longValue();
        int at = number(step.get(1));
        if (at != current) {
          current = at;
          before = differences.size();
          Map<String, Object> one = map(cases.get(at));
          app = apps.get(number(one.get("set")));
          policy = map(one.get("policy"));
          app.rows.insert(map(one.get("user")));
          jar.clear();
          names.clear();
          values.clear();
          counts.clear();
          codes.clear();
          ((List<?>) CASES.get("secrets")).forEach(secret -> met((String) secret, "secret"));
          row = null;
        }
        if (differences.size() > before) {
          // (what follows a difference in a sign-in is of no interest)
          continue;
        }
        String id = (String) map(map(cases.get(at)).get("user")).get("id");
        String op = (String) step.get(2);
        if (op.equals("forget")) {
          jar.clear();
          continue;
        }
        if (!op.equals("request")) {
          change(app, op, id, step);
          continue;
        }
        EVENTS.clear();
        MockHttpServletResponse response = ask(app.web, step, jar);
        String what = AtJson.write(step.subList(3, 7)) + " " + AtJson.write(policy);
        compare(i, "status of " + what, step.get(7), (long) response.getStatus());
        List<Object> cookies = new ArrayList<>();
        for (String line : response.getHeaders("Set-Cookie")) {
          cookies.add(cookie(line, jar));
        }
        String text = response.getContentAsString(StandardCharsets.UTF_8);
        Object answer = text.isEmpty() ? null : AtJson.parse(text);
        if (answer instanceof Map<?, ?> told && told.get("inputRequired") != null) {
          Map<String, Object> asked = map(told.get("inputRequired"));
          map(asked.get("payload")).remove("$i18n", Map.of());
          String payload = AtJson.write(sorted(asked.get("payload")));
          int known = payloads.indexOf(payload);
          asked.put("payload", known < 0 ? payload : (Object) (long) known);
        }
        for (int k = 0; k < EVENTS.size(); k++) {
          if (EVENTS.get(k) instanceof List<?> event && event.get(0).equals("message") && event.get(4) != null) {
            codes.add((String) event.get(4));
            List<Object> known = new ArrayList<>(event);
            known.set(4, "@code" + (codes.size() - 1));
            EVENTS.set(k, known);
          }
        }
        if (step.get(8) instanceof Map<?, ?> told && told.get("inputRequired") != null) {
          // (the same form may be there twice, with its messages in another order)
          Map<String, Object> asked = map(told.get("inputRequired"));
          asked.put(
              "payload", (long) payloads.indexOf(payloads.get(number(asked.get("payload")))));
        }
        compare(i, "answer to " + what, step.get(8), answer);
        compare(i, "cookies of " + what, step.get(9), cookies);
        compare(i, "events of " + what, step.get(10), EVENTS);
        row = step.size() > 12 ? step.get(12) : row;
        compare(i, "row after " + what, row, app.rows.find(Map.of("id", id)).get(0).toMap());
        compare(
            i, "sessions after " + what, step.get(11),
            (long) app.context.getBean(Sessions.class).of(id).size());
      }
      assertEquals(
          "0 differ\n",
          differences.size()
              + " differ\n"
              + String.join("\n", differences.subList(0, Math.min(6, differences.size()))));
    } finally {
      apps.forEach(app -> app.context.close());
    }
  }

  private static void change(Running app, String op, String id, List<?> step) {
    Users<Row> users = app.users;
    switch (op) {
      case "lock" -> users.lock(id, "because", null);
      case "unlock" -> users.unlock(id);
      case "activate" -> users.activate(id);
      case "deactivate" -> users.deactivate(id);
      case "removeFactor" -> users.removeFactor(id, (String) step.get(3));
      case "addFactor" ->
          users.addFactor(
              id, new SecondFactor((String) step.get(3), true, (String) step.get(4)));
      case "endSessions" -> app.context.getBean(Sessions.class).revokeAll(id);
      default -> {
        try {
          users.setPassword(id, (String) step.get(3));
        } catch (UserException e) {
          // (as there)
        }
      }
    }
  }

  private MockHttpServletResponse ask(MockMvc web, List<?> step, Map<String, String> jar)
      throws Exception {
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.post("/auth/" + step.get(3))
            .contentType("application/json")
            .content(AtJson.write(real(step.get(6))).getBytes(StandardCharsets.UTF_8))
            .with(
                one -> {
                  one.setRemoteAddr("");
                  return one;
                });
    if (step.get(4) != null) {
      request.header("Accept-Language", step.get(4));
    }
    if (step.get(5) != null) {
      request.header("User-Agent", step.get(5));
    }
    jar.forEach((name, value) -> request.cookie(new Cookie(name, value)));
    return web.perform(request).andReturn().getResponse();
  }

  private List<Object> cookie(String line, Map<String, String> jar) {
    String[] parts = line.split("; ?");
    int at = parts[0].indexOf('=');
    String name = parts[0].substring(0, at);
    String value = parts[0].substring(at + 1);
    jar.put(name, value);
    Map<String, String> attributes = new HashMap<>();
    for (String part : Arrays.asList(parts).subList(1, parts.length)) {
      String[] both = part.split("=", 2);
      String key = both[0].toLowerCase(Locale.ROOT);
      if (!key.equals("expires")) {
        attributes.put(key, both.length == 1 ? "true" : both[1].toLowerCase(Locale.ROOT));
      }
    }
    return List.of(
        name,
        met(value, name),
        String.join(
            "; ",
            ATTRIBUTES.stream()
                .filter(attributes::containsKey)
                .map(one -> one + "=" + attributes.get(one))
                .toList()));
  }
}
