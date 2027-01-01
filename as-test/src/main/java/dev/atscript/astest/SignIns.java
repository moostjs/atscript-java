package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.auth.Credential;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.Tokens;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Sessions in a table of this database: those that are long over go by themselves. */
@RestController
@RequestMapping("/db/sign-ins")
class SignIns {
  private static final long HOUR = Duration.ofHours(1).toMillis();

  private final Database database;
  private final Rows<SiSession> sessions;
  private final Rows<SiDevice> devices;

  SignIns(Database database) {
    this.database = database;
    this.sessions = Rows.of(SiSession.TYPE, database);
    this.devices = Rows.of(SiDevice.TYPE, database);
  }

  private TableSessions open() {
    return new TableSessions(SiSession.TYPE, database);
  }

  private static Credential ends(long at, long rotatedAt) {
    return new Credential(
        "ada", true, at - 1000 * HOUR, at, "s", null, rotatedAt, null, 0, Map.of(), Map.of("shop", "north"));
  }

  private static Credential ends(long at) {
    return ends(at, 0);
  }

  private List<String> left() {
    return sessions.find(Map.of()).stream().map(SiSession::token).sorted().toList();
  }

  /** A clock that shows the first of these. */
  private static Clock reading(long[] now) {
    return new Clock() {
      @Override
      public Instant instant() {
        return Instant.ofEpochMilli(now[0]);
      }

      @Override
      public ZoneOffset getZone() {
        return ZoneOffset.UTC;
      }

      @Override
      public Clock withZone(java.time.ZoneId zone) {
        return this;
      }
    };
  }

  /** What is left after new ones, each step in the order of the names. */
  @PostMapping("/sweep")
  Map<String, Object> sweep() {
    devices.removeMany(Map.of());
    sessions.removeMany(Map.of());
    long now = System.currentTimeMillis();
    Map<String, Object> out = new LinkedHashMap<>();
    TableSessions quiet = open().keepOverForGood();
    quiet.put("a-old", ends(now - 48 * HOUR));
    quiet.put("b-old", ends(now - 24 * HOUR - 60_000));
    quiet.put("c-recent", ends(now - 23 * HOUR));
    quiet.put("d-used", ends(now + HOUR, now - 900 * HOUR));
    quiet.put("e-live", ends(now + HOUR));
    out.put("before", left());
    open().put("f-new", ends(now + HOUR));
    out.put("after", left());

    // A row of the app holds one: it stays, and the sign-in works
    quiet.put("a-held", ends(now - 48 * HOUR));
    devices.insert(Map.of("id", 1, "session", "a-held"));
    open().put("g-new", ends(now + HOUR));
    out.put("held", left());
    TableSessions opened = open();
    database.transaction(
        () -> {
          opened.put("g-tx1", ends(now + HOUR));
          opened.put("g-tx2", ends(now + HOUR));
          return null;
        });
    out.put("inTransaction", left());
    devices.removeMany(Map.of());
    open().put("h-new", ends(now + HOUR));
    out.put("free", left());

    IntStream.range(0, 510).forEach(i -> quiet.put("z-" + i, ends(now - 48 * HOUR)));
    open().put("i-new", ends(now + HOUR));
    out.put("many", left().stream().filter(token -> token.startsWith("z-")).count());
    return out;
  }

  /** A session that is refreshed while old rows go. */
  @PostMapping("/refresh")
  Map<String, Object> refresh() {
    sessions.removeMany(Map.of());
    long[] now = {System.currentTimeMillis()};
    Clock clock = reading(now);
    Sessions kept =
        Sessions.in(new TableSessions(SiSession.TYPE, database, clock))
            .clock(clock)
            .accessTime(Duration.ofHours(1))
            .refresh(new Refresh(Duration.ofDays(30), Refresh.Rotation.ALWAYS, Duration.ofSeconds(30), false))
            .build();
    Tokens pair = kept.start("ada", new Sessions.Grant().with(Map.of("shop", "north")));
    for (int i = 0; i < 9; i++) {
      now[0] += Duration.ofDays(3).toMillis();
      pair = kept.refresh(pair.refresh());
      Credential other =
          new Credential("bob", false, now[0], now[0] + HOUR, "b", null, 0, null, 0, Map.of(), Map.of());
      new TableSessions(SiSession.TYPE, database, clock).put(UUID.randomUUID().toString(), other);
    }
    Session session = kept.look(pair.access()).orElseThrow();
    return Map.of(
        "userId", session.userId(),
        "shop", session.data().get("shop"),
        "access", sessions.count(Map.of("userId", "ada", "kind", "access")));
  }

  /** When a token was used last, in minutes after its start: written at most every five minutes. */
  @PostMapping("/used")
  Map<String, Object> used() {
    sessions.removeMany(Map.of());
    long start = System.currentTimeMillis();
    long[] now = {start};
    Clock clock = reading(now);
    Sessions kept =
        Sessions.in(new TableSessions(SiSession.TYPE, database, clock))
            .clock(clock)
            .accessTime(Duration.ofHours(24))
            .refresh(new Refresh(Duration.ofDays(30), Refresh.Rotation.ALWAYS, Duration.ofSeconds(30), false))
            .seen(Sessions.Seen.REQUEST)
            .build();
    Function<String, Object> seen =
        user -> {
          long at = kept.of(user).get(0).lastSeenAt();
          return at == 0 ? null : (at - start) / 60_000.0;
        };

    String token = kept.start("ada", new Sessions.Grant().with(Map.of("shop", "north")).noRefresh()).access();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("unused", seen.apply("ada"));
    List<Object> requests = new ArrayList<>();
    for (int minute : new int[] {1, 3, 5, 6, 10, 90}) {
      now[0] = start + minute * 60_000L;
      kept.look(token).orElseThrow();
      requests.add(seen.apply("ada"));
    }
    out.put("requests", requests);
    Tokens pair = kept.start("bob", new Sessions.Grant().with(Map.of("shop", "south")));
    kept.look(pair.access()).orElseThrow();
    now[0] += 20 * 60_000;
    kept.refresh(pair.refresh());
    out.put("shop", kept.look(token).orElseThrow().data().get("shop"));
    out.put("refreshed", seen.apply("bob"));
    return out;
  }
}
