package dev.atscript.auth.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.Translator;
import dev.atscript.auth.Lockout;
import dev.atscript.auth.Passkeys;
import dev.atscript.auth.PasswordHashes;
import dev.atscript.auth.PasswordRule;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.Tokens;
import dev.atscript.auth.Totp;
import dev.atscript.auth.User;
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
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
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

  public record OwnSignUpForm(Map<String, Object> toMap) implements AtModel {
    public static final AtType<OwnSignUpForm> TYPE =
        new AtType<>(
            OwnSignUpForm.class,
            GRAPH.type("signin.as", "OwnSignUpForm"),
            row -> new OwnSignUpForm(map(row)));
  }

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
              message.expiresIn() == null ? null : message.expiresIn().toMillis(), message.link(),
              message.device(), message.left() == null ? null : (long) message.left()));
    }

    @Override
    protected void later(Runnable sending) {
      sending.run();
    }

    @Override
    protected RecoveryWay recovery(SignInState state) {
      return RecoveryWay.valueOf(text("recovery"));
    }

    @Override
    protected boolean recoversByFactor(SignInState state) {
      return is("byFactor");
    }

    @Override
    protected boolean recoveryUnlocks(SignInState state) {
      return is("unlocks");
    }

    @Override
    protected boolean signsInAfterRecovery(SignInState state) {
      return is("signsInRecovered");
    }

    @Override
    protected boolean takesSignUps(SignInState state) {
      return is("signUps");
    }

    @Override
    protected boolean signsUpWithUsername(SignInState state) {
      return is("namesThemselves");
    }

    @Override
    protected Map<SignInForm, Class<?>> forms() {
      Map<?, ?> set = map(((List<?>) CASES.get("settings")).get(Integer.getInteger("signin.set")));
      return set.containsKey("ownForm") ? Map.of(SignInForm.SIGN_UP, OwnSignUpForm.class) : Map.of();
    }

    @Override
    protected Map<String, Object> newUser(SignInState state) {
      return map(policy.get("newUser"));
    }

    @Override
    protected boolean mayInvite(SignInState state, Session by) {
      return is("mayInvite");
    }

    @Override
    protected List<String> rolesToGive(SignInState state, Session by) {
      return policy.get("roles") == null ? super.rolesToGive(state, by) : texts("roles");
    }

    @Override
    protected boolean invitesAgain(SignInState state, Session by, User<Row> invited, boolean same) {
      return same || is("again");
    }

    @Override
    protected boolean returnsInvitations(SignInState state) {
      return is("returnsLink");
    }

    @Override
    protected boolean choosesUsername(SignInState state) {
      return is("choosesName");
    }

    @Override
    protected boolean signsInAfterInvitation(SignInState state) {
      return is("signsInInvited");
    }

    @Override
    protected void afterRecovery(SignInState state) {
      EVENTS.add(List.of("afterRecovery", state.userId()));
    }

    @Override
    protected void afterSignUp(SignInState state) {
      EVENTS.add(List.of("afterSignUp", state.userId()));
    }

    @Override
    protected void afterInvitation(SignInState state) {
      EVENTS.add(List.of("afterInvitation", state.userId()));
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
      return new Alternatives(text("recoveryUrl"), text("signupUrl"), is("link"), is("byPasskey"));
    }

    @Override
    protected Factors factors(SignInState state) {
      return new Factors(Factors.Need.valueOf(text("need")), texts("methods"));
    }

    @Override
    protected boolean offersPasskey(SignInState state) {
      return is("offersPasskey");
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
  private static final Pattern ID =
      Pattern.compile("(?!00000000)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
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
    if (value.startsWith("@")) {
      return value;
    }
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
        case "inviteNonce" -> met(text, "nonce");
        case "challenge" -> met(text, "challenge");
        case "id" -> {
          // (the id of a user as passkeys have it)
          String id = text.length() == 48 ? new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8) : "";
          yield id.matches("[0-9a-f-]{36}") ? "@handle:" + named(id, "") : named(text, "");
        }
        default -> text.startsWith("https:") && text.contains("?wfs=")
            ? text.substring(0, text.indexOf("?wfs=") + 5)
                + met(text.substring(text.indexOf("?wfs=") + 5), "state")
            : ID.matcher(text).matches() ? met(text, "user") : names.getOrDefault(text, REST.matcher(text).matches() ? "#" : text);
      };
    }
    if (value instanceof List<?> list) {
      return list.stream()
          .map(
              one ->
                  switch (key) {
                    case "list" -> met((String) one, "recovery");
                    case "recoveryCodes" -> recovery((String) one);
                    default -> named(one, "");
                  })
          .toList();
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

  /** The code a stored hash is of. */
  private String recovery(String hash) {
    return values.entrySet().stream()
        .filter(one -> one.getKey().startsWith("@recovery"))
        .filter(one -> people.stream().anyMatch(id -> id != null && hash(id, one.getValue()).equals(hash)))
        .map(Map.Entry::getKey)
        .findFirst()
        .orElse("#");
  }

  private static String hash(String id, String code) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256")
                  .digest((id + ":" + code.replace("-", "")).getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final Pattern STATE = Pattern.compile("(.*)(@state[0-9]+)");

  /** Tokens go by the names they have there: here the client gets a new one more often. */
  private void align(Object expected, Object got) {
    if (expected instanceof List<?> one && got instanceof List<?> two) {
      for (int i = 0; i < Math.min(one.size(), two.size()); i++) {
        align(one.get(i), two.get(i));
      }
    } else if (expected instanceof Map<?, ?> one && got instanceof Map<?, ?> two) {
      one.forEach((name, value) -> align(value, two.get(name)));
    } else if (expected instanceof String one && got instanceof String two) {
      Matcher name = STATE.matcher(one);
      if (name.matches() && two.startsWith(name.group(1))) {
        String token = two.substring(name.group(1).length());
        names.put(token, name.group(2));
        values.put(name.group(2), token);
      }
    }
  }

  private static final Pattern PASSKEY =
      Pattern.compile("@passkey:(add|get):(\\d):(\\w+):(@challenge\\d+|none):(\\d)");
  private static final List<Device> DEVICES =
      ((List<?>) CASES.get("devices")).stream().map(one -> Device.of(map(one))).toList();

  /** What a device answers: a new passkey or a sign-in, right or not. */
  private String played(Matcher one) {
    Device device = DEVICES.get(Integer.parseInt(one.group(2)));
    String how = one.group(3);
    device.origin = how.equals("origin") ? "https://other.example" : "https://app.example";
    int flags = device.flags;
    device.flags = how.equals("unverified") ? Device.PRESENT : flags;
    try {
      String challenge = values.getOrDefault(one.group(4), "none");
      return one.group(1).equals("add")
          ? device.create(challenge)
          : device.get(challenge, how.equals("silent") ? null : people.get(Integer.parseInt(one.group(5))));
    } finally {
      device.flags = flags;
    }
  }

  private List<String> people = List.of();

  private Object real(Object value) {
    if (value instanceof String text) {
      Matcher passkey = PASSKEY.matcher(text);
      if (passkey.matches()) {
        return played(passkey);
      }
      if (text.startsWith("@loose")) {
        return values.get("@recovery" + text.substring(6)).toLowerCase(Locale.ROOT).replace('-', ' ').replace('0', 'o');
      }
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
                "atscript.auth.links.login=https://app.example/LOGIN_LINK",
                "atscript.auth.links.recovery=https://app.example/RECOVERY_LINK",
                "atscript.auth.links.invitation=https://app.example/INVITATION",
                "atscript.auth.links.sent=1000",
                "atscript.auth.links.same-browser=" + settings.get("sameBrowser"),
                "atscript.auth.lockouts=" + settings.get("lockouts"),
                "atscript.auth.codes.attempts=" + codes.get("attempts"),
                "atscript.auth.codes.wrong=" + codes.get("wrong"),
                "atscript.auth.codes.wrong-overall=" + codes.get("wrongOverall"),
                "atscript.auth.codes.sent=" + codes.get("sent"),
                "atscript.auth.codes.sent-to-user=100000"));
    if (settings.containsKey("passkeys")) {
      properties.add("atscript.auth.passkeys.rp-id=app.example");
    }
    if (settings.containsKey("recoveryCodes")) {
      properties.add("atscript.auth.recovery-codes=true");
    }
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
      List<Map<String, String>> jars = List.of(new LinkedHashMap<>(), new LinkedHashMap<>());
      String other = null;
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
          jars.forEach(Map::clear);
          other = null;
          names.clear();
          values.clear();
          counts.clear();
          codes.clear();
          ((List<?>) CASES.get("secrets")).forEach(secret -> met((String) secret, "secret"));
          ((List<?>) CASES.get("recovery")).forEach(code -> met((String) code, "recovery"));
          row = null;
        }
        if (differences.size() > before && !step.get(2).equals("remove")) {
          // (what follows a difference in a sign-in is of no interest)
          continue;
        }
        String id = (String) map(map(cases.get(at)).get("user")).get("id");
        String op = (String) step.get(2);
        int which = number(step.get(op.equals("request") ? 12 : 3));
        if (op.equals("forget")) {
          jars.get(which).clear();
          continue;
        }
        if (op.equals("signIn")) {
          Tokens tokens = app.context.getBean(Sessions.class).start(id);
          jars.get(which).put("aooth_session", tokens.access());
          continue;
        }
        if (op.equals("remove")) {
          // (it may have come to nothing after a difference)
          if (which == 0 || other != null) {
            app.rows.removeMany(Map.of("id", which == 0 ? id : other));
          }
          continue;
        }
        String invited = "new" + at + "@example.com";
        if (!op.equals("request")) {
          change(app, op, which == 0 ? id : other, step);
          other = met(app, id, other, invited);
          continue;
        }
        Map<String, String> jar = jars.get(which);
        EVENTS.clear();
        people = Arrays.asList(id, other);
        MockHttpServletResponse response = ask(app.web, step, jar);
        String what = AtJson.write(step.subList(3, 7)) + " " + AtJson.write(policy);
        compare(i, "status of " + what, step.get(7), (long) response.getStatus());
        other = met(app, id, other, invited);
        List<Object> cookies = new ArrayList<>();
        align(step.get(10), EVENTS);
        List<Object> events = named();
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
        if (step.get(8) instanceof Map<?, ?> told && told.get("inputRequired") != null) {
          // (the same form may be there twice, with its messages in another order)
          Map<String, Object> asked = map(told.get("inputRequired"));
          asked.put(
              "payload", (long) payloads.indexOf(payloads.get(number(asked.get("payload")))));
        }
        align(step.get(8), answer);
        compare(i, "answer to " + what, step.get(8), answer);
        compare(i, "cookies of " + what, step.get(9), cookies);
        compare(i, "events of " + what, step.get(10), events);
        row = step.size() > 13 ? step.get(13) : row;
        List<Object> rows = new ArrayList<>();
        List<Object> sessions = new ArrayList<>();
        for (String one : Arrays.asList(id, other)) {
          Map<String, Object> found =
              one == null ? null : new HashMap<>(app.rows.find(Map.of("id", one)).get(0).toMap());
          if (found != null) {
            found.remove("version");
          }
          rows.add(found);
          sessions.add(one == null ? 0L : app.context.getBean(Sessions.class).of(one).size());
        }
        compare(i, "row after " + what, row, rows);
        compare(i, "sessions after " + what, step.get(11), sessions);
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

  /** What the app was told, with names for codes. */
  @SuppressWarnings("unchecked")
  private List<Object> named() {
    List<Object> out = new ArrayList<>();
    for (Object one : EVENTS) {
      List<Object> event = new ArrayList<>((List<Object>) one);
      if (event.get(0).equals("message") && event.get(4) != null) {
        codes.add((String) event.get(4));
        event.set(4, "@code" + (codes.size() - 1));
      }
      out.add(named(event, ""));
    }
    return out;
  }

  /** The id of the second user of a case, once there. */
  private String met(Running app, String first, String id, String name) {
    List<Row> found = id == null ? List.of() : app.rows.find(Map.of("id", id));
    if (found.isEmpty()) {
      Object either = Map.of("$in", List.of(name, name.toUpperCase(Locale.ROOT)));
      found =
          app.rows.find(
              Map.of("id", Map.of("$ne", first), "$or", List.of(Map.of("username", either), Map.of("email", either))));
    }
    if (found.isEmpty()) {
      return null;
    }
    String there = (String) found.get(0).toMap().get("id");
    met(there, "user");
    return there;
  }

  private static void change(Running app, String op, String id, List<?> step) {
    Users<Row> users = app.users;
    switch (op) {
      case "lock" -> users.lock(id, "because", null);
      case "unlock" -> users.unlock(id);
      case "activate" -> users.activate(id);
      case "deactivate" -> users.deactivate(id);
      case "removeFactor" -> users.removeFactor(id, (String) step.get(4));
      case "addFactor" ->
          users.addFactor(
              id, new SecondFactor((String) step.get(4), true, (String) step.get(5)));
      case "saveCodes" -> {
        try {
          List<String> codes =
              ((List<?>) CASES.get("recovery")).stream().skip(4).map(String.class::cast).toList();
          RecoveryCodes.of(users).save(id, codes, user -> {});
        } catch (UserException e) {
          // (without a second factor)
        }
      }
      case "removePasskey" ->
          ((Passkeys<?>) app.context.getBean(Passkeys.class)).remove(id, (String) step.get(4), true, user -> true);
      case "revokeInvitation" -> users.revokeInvitation(id);
      case "rename" -> users.update(id, Map.of("username", step.get(4)));
      case "endSessions" -> app.context.getBean(Sessions.class).revokeAll(id);
      default -> {
        try {
          users.setPassword(id, (String) step.get(4));
        } catch (UserException e) {
          // (as there)
        }
      }
    }
  }

  private MockHttpServletResponse ask(MockMvc web, List<?> step, Map<String, String> jar)
      throws Exception {
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.post(URI.create("/auth/" + step.get(3)))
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
