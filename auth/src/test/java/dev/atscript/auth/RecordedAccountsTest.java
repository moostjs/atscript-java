package dev.atscript.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import dev.atscript.auth.Recorded.Names;
import dev.atscript.auth.Recorded.Row;
import dev.atscript.auth.Recorded.Time;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/** Random things done with users and sessions come out as with {@code @aooth/user} and {@code @aooth/auth}. */
class RecordedAccountsTest {
  private final Names names = new Names();
  private final Time time = new Time();
  private final List<String> differences = new ArrayList<>();

  private Object outcome(Supplier<Object> run) {
    try {
      Object out = run.get();
      return Values.of("ok", names.named(out));
    } catch (UserException e) {
      return Values.of(
          "error", e.type().name(), "message", e.getMessage(), "details", names.named(e.details()));
    } catch (TokenException e) {
      return Values.of("error", e.type().name(), "details", names.named(e.details()));
    }
  }

  private void compare(int step, String what, Object expected, Object got) {
    String theirs = AtJson.write(names.named(expected));
    String ours = AtJson.write(names.named(got));
    if (!theirs.equals(ours)) {
      differences.add(step + " " + what + "\n  expected " + theirs + "\n  got      " + ours);
    }
  }

  private void none() {
    assertEquals(
        "0 differ\n",
        differences.size()
            + " differ\n"
            + String.join("\n", differences.subList(0, Math.min(5, differences.size()))));
  }

  private static long number(Object value) {
    return ((Number) value).longValue();
  }

  // ── Users ─────────────────────────────────────────────────────────────────

  static PasswordRule rule(String name, int n) {
    return switch (name) {
      case "minLength" -> PasswordRule.minLength(n);
      case "upperCase" -> PasswordRule.upperCase(n);
      case "lowerCase" -> PasswordRule.lowerCase(n);
      case "digits" -> PasswordRule.digits(n);
      case "specialCharacters" -> PasswordRule.specialCharacters(n);
      default -> PasswordRule.maxRepeated(n);
    };
  }

  @Test
  void usersAreAsInTheTypeScriptLibrary() {
    Map<String, Object> data = Recorded.json("users.json");
    JdbcDatabase database = Recorded.database("empty.db");
    List<Users<Row>> services = new ArrayList<>();
    for (Object one : (List<?>) data.get("settings")) {
      Map<String, Object> set = Values.map(one);
      services.add(
          Users.of(Recorded.USERS, database)
              .hashes(PasswordHashes.DEFAULT.withWork(16, 1, 1))
              .rules(
                  ((List<?>) set.get("rules"))
                      .stream()
                          .map(rule -> rule((String) ((List<?>) rule).get(0), (int) number(((List<?>) rule).get(1))))
                          .toArray(PasswordRule[]::new))
              .history((int) number(set.get("history")))
              .maxAge(Duration.ofMillis(number(set.get("maxAge"))))
              .lockout(
                  new Lockout((int) number(set.get("attempts")), Duration.ofMillis(number(set.get("time")))))
              .deviceSecret((String) data.get("secret"))
              .clock(time)
              .build());
    }
    Map<String, Object> last = new HashMap<>();
    List<?> steps = (List<?>) data.get("steps");
    for (int i = 0; i < steps.size(); i++) {
      List<?> step = (List<?>) steps.get(i);
      String op = (String) step.get(0);
      List<?> args = (List<?>) names.real(step.get(1));
      time.now = number(args.get(0));
      Users<Row> users = services.get((int) number(args.get(1)));
      List<?> given = args.subList(2, args.size());
      Object got = outcome(() -> run(users, op, given));
      String what = op + " " + AtJson.write(args);
      compare(i, what, step.get(2), got);
      String id =
          switch (op) {
            case "login", "check", "create", "findByHandle" -> op.equals("create")
                ? (String) Values.map(given.get(2)).get("id")
                : null;
            default -> (String) given.get(0);
          };
      if (step.size() > 3) {
        last.put(id == null ? idOf(step.get(3)) : id, step.get(3));
      }
      if (id != null) {
        compare(
            i, "row after " + what, last.get(id), users.find(id).map(User::values).orElse(null));
      } else if (step.size() > 3 && step.get(3) != null) {
        compare(
            i, "row after " + what, step.get(3),
            users.find(idOf(step.get(3))).map(User::values).orElse(null));
      }
    }
    assertTrue(steps.size() > 1000);
    none();
  }

  private static String idOf(Object row) {
    return (String) Values.map(row).get("id");
  }

  private static Object run(Users<Row> users, String op, List<?> args) {
    String id = (String) args.get(0);
    String text = args.size() > 1 && args.get(1) instanceof String value ? value : null;
    switch (op) {
      case "create":
        return users.create(id, text, Values.map(args.get(2))).id();
      case "findByHandle":
        return users.findByHandle(id).map(User::id).orElse(null);
      case "login":
        return told(users.login(id, text));
      case "check":
        return told(
            users.check(
                id, text,
                new Lockout((int) number(args.get(2)), Duration.ofMillis(number(args.get(3))))));
      case "checkCanSignIn":
        return users.checkCanSignIn(id).id();
      case "recordLogin":
        users.recordLogin(id, Values.is(args.get(1)));
        return null;
      case "reauthenticate":
        return users.reauthenticate(id, text).id();
      case "changePassword":
        return users.changePassword(id, text, (String) args.get(2));
      case "setPassword":
        return users.setPassword(id, text);
      case "weaken":
        users.update(id, Map.of("password", Map.of("hash", args.get(2))));
        return null;
      case "update":
        users.update(id, Values.map(args.get(1)));
        return null;
      case "acceptInvitation":
        return users.acceptInvitation(id, text);
      case "claimInvitation":
        OptionalLong claimed =
            users.claimInvitation(id, text, (String) args.get(2), (String) args.get(3));
        return claimed.isEmpty() ? (Object) false : (Object) claimed.getAsLong();
      case "updateInvited":
        return users.updateInvited(id, text, user -> Values.map(args.get(2)));
      case "refreshInvitation":
        return users.refreshInvitation(id, Values.map(args.get(1)));
      case "revokeInvitation":
        return users.revokeInvitation(id);
      case "activate":
        users.activate(id, text);
        return null;
      case "deactivate":
        users.deactivate(id);
        return null;
      case "lock":
        users.lock(id, text, Duration.ofMillis(number(args.get(2))));
        return null;
      case "unlock":
        users.unlock(id);
        return null;
      case "addFactor":
        users.addFactor(id, new SecondFactor(text, Values.is(args.get(2)), (String) args.get(3)));
        return null;
      case "confirmFactor":
        users.confirmFactor(id, text);
        return null;
      case "removeFactor":
        users.removeFactor(id, text);
        return null;
      case "setDefaultFactor":
        users.setDefaultFactor(id, text);
        return null;
      case "setSendsAtOnce":
        users.setSendsAtOnce(id, Values.is(args.get(1)));
        return null;
      case "factors":
        User<Row> user = users.get(id);
        return user.factors().stream()
            .filter(SecondFactor::confirmed)
            .map(
                one ->
                    Values.of(
                        "name", one.name(),
                        "isDefault", one.name().equals(user.defaultFactor()),
                        "masked", one.masked()))
            .toList();
      case "verifyTotp":
        users.verifyTotp(id, text);
        return null;
      case "verifyNewTotp":
        users.verifyNewTotp(id, text);
        return null;
      case "trustDevice":
        return users
            .trustDevice(id, text, Duration.ofMillis(number(args.get(2))), (String) args.get(3))
            .token();
      case "isTrusted":
        return users.isTrusted(id, text, (String) args.get(2));
      case "distrustDevice":
        users.distrustDevice(id, text);
        return null;
      case "seeDevice":
        return users
            .seeDevice(id, null, Duration.ofMillis(number(args.get(1))), null, (int) number(args.get(2)))
            .token();
      case "isSeen":
        return users.isSeen(id, text, Duration.ofMillis(number(args.get(2))));
      case "forgetDevices":
        users.forgetDevices(id);
        return null;
      case "emailOf":
        return users.emailOf(users.get(id));
      case "passwordExpired":
        return users.passwordExpired(users.get(id));
      case "storedHandle":
        return users.storedHandle(users.get(id), text);
      case "remove":
        users.remove(id);
        return null;
      default:
        throw new IllegalArgumentException(op);
    }
  }

  private static Object told(SignIn<Row> signIn) {
    return Values.of(
        "id", signIn.user().id(), "factorDue", signIn.factorDue(), "first", signIn.first());
  }

  // ── Sessions ──────────────────────────────────────────────────────────────

  private static Refresh refresh(Map<String, Object> set) {
    return new Refresh(
        Duration.ofMillis(number(set.get("ttl"))),
        Refresh.Rotation.valueOf(((String) set.get("rotation")).toUpperCase(Locale.ROOT)),
        Duration.ofMillis(set.get("rotationGraceMs") == null ? 30_000 : number(set.get("rotationGraceMs"))),
        "user".equals(set.get("reuseResponse")));
  }

  @Test
  void sessionsAreAsInTheTypeScriptLibrary() {
    Map<String, Object> data = Recorded.json("sessions.json");
    JdbcDatabase database = Recorded.database("empty.db");
    TableSessions store = new TableSessions(Recorded.SESSIONS, database, time);
    List<Sessions> services = new ArrayList<>();
    for (Object one : (List<?>) data.get("kinds")) {
      Map<String, Object> set = Values.map(one);
      Sessions.Builder builder =
          Sessions.in(store).clock(time).accessTime(Duration.ofMillis(number(set.get("accessTtl"))));
      if (set.get("refresh") != null) {
        builder.refresh(refresh(Values.map(set.get("refresh"))));
      }
      if (set.get("trackLastSeen") instanceof Map<?, ?> own) {
        builder.seen(Duration.ofMillis(number(own.get("every"))));
      } else if (set.get("trackLastSeen") != null) {
        builder.seen(
            set.get("trackLastSeen").equals("validate") ? Sessions.Seen.REQUEST : Sessions.Seen.REFRESH);
      }
      if (set.get("maxConcurrent") != null) {
        builder.atMost((int) number(set.get("maxConcurrent")), set.get("onLimit").equals("evict-oldest"));
      }
      services.add(builder.build());
    }
    List<?> steps = (List<?>) data.get("steps");
    for (int i = 0; i < steps.size(); i++) {
      List<?> step = (List<?>) steps.get(i);
      List<?> args = (List<?>) names.real(step.get(1));
      time.now = number(args.get(0));
      Sessions sessions = services.get((int) number(args.get(1)));
      String op = (String) step.get(0);
      Object got = outcome(() -> act(sessions, store, op, args.subList(2, args.size())));
      compare(i, op + " " + AtJson.write(step.get(1)), step.get(2), got);
    }
    assertTrue(steps.size() > 500);
    List<Object> rows = new ArrayList<>();
    for (Row row :
        Rows.of(Recorded.SESSIONS, database)
            .find(Map.of("expiresAt", Map.of("$gt", time.now)), Take.ALL.by("issuedAt").by("kind"))) {
      rows.add(row.toMap());
    }
    compare(steps.size(), "rows", data.get("rows"), rows);
    none();
  }

  private static Map<String, Object> told(Tokens tokens) {
    Map<String, Object> out =
        Values.of("access", tokens.access(), "accessExpiresAt", tokens.accessExpiresAt());
    if (tokens.refresh() != null) {
      out.put("refresh", tokens.refresh());
      out.put("refreshExpiresAt", tokens.refreshExpiresAt());
    }
    return out;
  }

  private static Object act(Sessions sessions, TableSessions store, String op, List<?> args) {
    String first = (String) args.get(0);
    switch (op) {
      case "start":
        Map<String, Object> options = Values.map(args.get(1));
        Sessions.Grant grant = new Sessions.Grant();
        Values.map(options.get("metadata")).forEach((name, value) -> grant.about(name, (String) value));
        if (options.get("tenant") != null) {
          grant.with(Map.of("tenant", options.get("tenant")));
        }
        if (options.get("kind") != null) {
          grant.kind((String) options.get("kind"));
        }
        if (options.get("ttl") != null) {
          grant.accessTime(Duration.ofMillis(number(options.get("ttl"))));
        }
        if (Boolean.FALSE.equals(options.get("refresh"))) {
          grant.noRefresh();
        } else if (options.get("refresh") != null) {
          grant.refreshTime(Duration.ofMillis(number(Values.map(options.get("refresh")).get("ttl"))));
        }
        Tokens tokens = sessions.start(first, grant);
        Map<String, Object> out = told(tokens);
        out.put("sessionId", store.get(Hmac.fingerprint(tokens.access())).sessionId());
        return out;
      case "look":
        return sessions
            .look(first)
            .map(
                one ->
                    Values.of(
                        "userId", one.userId(),
                        "sessionId", one.sessionId(),
                        "tokenId", one.tokenId(),
                        "kind", one.kind(),
                        "expiresAt", one.expiresAt(),
                        "data", one.data()))
            .orElse(null);
      case "refresh":
        return told(sessions.refresh(first));
      case "revoke":
        sessions.revoke(first);
        return null;
      case "revokeAll":
        sessions.revokeAll(first);
        return null;
      case "endSession":
        sessions.endSession(first, (String) args.get(1));
        return null;
      case "endOthers":
        return sessions.endOthers(first, (String) args.get(1));
      case "of":
        return sessions.of(first, args.get(1).equals("*") ? new String[] {"session", "pat"} : new String[0])
            .stream()
            .map(
                one ->
                    Values.of(
                        "sessionId", one.sessionId(),
                        "createdAt", one.createdAt(),
                        "expiresAt", one.expiresAt(),
                        "lastSeenAt", one.lastSeenAt(),
                        "metadata", one.metadata(),
                        "kind", one.kind()))
            .toList();
      default:
        throw new IllegalArgumentException(op);
    }
  }
}
