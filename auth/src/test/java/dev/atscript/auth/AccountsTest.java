package dev.atscript.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.atscript.Translator;
import dev.atscript.auth.Recorded.Row;
import dev.atscript.auth.Recorded.Time;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.db.Translation;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/** Formats others read as well, and what happens at the same time. */
class AccountsTest {
  private static final PasswordHashes FAST = PasswordHashes.DEFAULT.withWork(16, 1, 1);
  private static final Duration MINUTE = Duration.ofMinutes(1);

  private static List<List<?>> lists(Object value) {
    return ((List<?>) value).stream().<List<?>>map(one -> (List<?>) one).toList();
  }

  // ── Formats ───────────────────────────────────────────────────────────────

  private final Map<String, Object> formats = Recorded.json("formats.json");

  @Test
  void hashesAreThoseOfTheTypeScriptLibrary() {
    PasswordHashes hashes = PasswordHashes.DEFAULT.withWork(1024, 8, 2).withPepper("salt & ");
    for (List<?> one : lists(formats.get("hashes"))) {
      String password = (String) one.get(0);
      String hash = (String) one.get(1);
      assertTrue(hashes.matches(password, hash));
      assertFalse(hashes.matches(password + "x", hash));
      assertFalse(hashes.withPepper("").matches(password, hash));
      assertFalse(hashes.weaker(hash));
      assertTrue(PasswordHashes.DEFAULT.weaker(hash));
      assertEquals(hash.length(), hashes.hash(password).length());
    }
  }

  /** RFC 7914, 12. */
  @Test
  void scryptIsThatOfTheStandard() {
    String hash = "$scrypt$N=1024,r=8,p=16,l=64$TmFDbA$" + rfc();
    assertTrue(PasswordHashes.DEFAULT.matches("password", hash));
  }

  private static String rfc() {
    byte[] value =
        HexFormat.of()
            .parseHex(
                "fdbabe1c9d3472007856e7190d01e9fe7c6ad7cbc8237830e77376634b3731622eaf30d92e22a3886ff109279d9830da"
                    + "c727afb94a83ee6d8360cbdfa2cc0640");
    return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
  }

  @Test
  void aHashThatCannotBeReadIsOfNoPassword() {
    String good = FAST.hash("x");
    for (String wrong :
        List.of(
            "", "x", "$scrypt$", "$scrypt$$$", "$scrypt$N=16,r=1,p=1,l=64$AA", "$scrypt$N=15,r=1,p=1,l=1$AA$AA",
            "$scrypt$N=1073741824,r=8,p=1,l=1$AA$AA", "$scrypt$N=16,r=-1,p=1,l=1$AA$AA",
            "$scrypt$N=16,r=1,p=1,l=0$AA$", "$scrypt$N=16,r=1,p=1,l=1$?$AA", good + "$", good + "A",
            "$scrypt$N$AA$AA", "$2b$10$abc")) {
      assertFalse(FAST.matches("x", wrong), wrong);
      assertFalse(FAST.weaker(wrong), wrong);
      FAST.evenOut("x", wrong);
    }
    assertThrows(IllegalArgumentException.class, () -> FAST.withWork(1000, 8, 1));
    assertThrows(IllegalArgumentException.class, () -> FAST.withWork(1 << 22, 8, 1));
    String random = FAST.random(3);
    assertEquals(8, random.length());
    assertNotEquals(random, FAST.random(3));
    for (PasswordRule rule :
        List.of(
            PasswordRule.upperCase(1), PasswordRule.lowerCase(1), PasswordRule.digits(1),
            PasswordRule.specialCharacters(1))) {
      assertTrue(rule.allows(random), random);
    }
  }

  @Test
  void rulesAreThoseOfTheTypeScriptLibrary() {
    for (List<?> one : lists(formats.get("rules"))) {
      PasswordRule rule = RecordedAccountsTest.rule((String) one.get(0), ((Number) one.get(1)).intValue());
      Map<String, Object> sent = rule.sent();
      assertEquals(
          one.subList(2, 6),
          List.of(sent.get("rule"), sent.get("description"), sent.get("errorMessage"), sent.get("code")));
    }
    for (List<?> one : lists(formats.get("checks"))) {
      PasswordRule rule = RecordedAccountsTest.rule((String) one.get(1), ((Number) one.get(2)).intValue());
      assertEquals(one.get(3), rule.allows((String) one.get(0)), one.toString());
    }
    PasswordRule own = PasswordRule.of("Not acme", "Do not use acme", password -> !password.contains("acme"));
    assertNull(own.sent());
    assertEquals(
        Map.of("rule", "(v) => !v.includes('acme')", "description", "Not acme", "errorMessage", "Do not use acme"),
        own.script("(v) => !v.includes('acme')").sent());
  }

  @Test
  void codesAreThoseOfAuthenticatorApps() {
    for (List<?> one : lists(formats.get("codes"))) {
      Clock at = Clock.fixed(Instant.ofEpochMilli(((Number) one.get(1)).longValue()), ZoneOffset.UTC);
      assertEquals(one.get(2), Totp.code((String) one.get(0), at));
    }
    for (List<?> one : lists(formats.get("uris"))) {
      assertEquals(one.get(2), Totp.uri("ABC", (String) one.get(0), (String) one.get(1)));
    }
    for (List<?> one : lists(formats.get("masks"))) {
      assertEquals(
          one.get(2), new SecondFactor((String) one.get(0), true, (String) one.get(1)).masked());
    }
    String secret = Totp.secret();
    assertTrue(secret.matches("[A-Z2-7]{32}"));
    assertNotEquals(secret, Totp.secret());
    // RFC 6238, appendix B, with six digits
    assertEquals(
        "287082",
        Totp.code("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", Clock.fixed(Instant.ofEpochSecond(59), ZoneOffset.UTC)));
  }

  // ── Tables ────────────────────────────────────────────────────────────────

  @Test
  void readsSessionsOfTheTypeScriptLibrary() {
    Map<String, Object> tokens = Recorded.json("tokens.json");
    Time time = new Time();
    time.now = ((Number) tokens.get("now")).longValue();
    Sessions sessions =
        Sessions.in(new TableSessions(Recorded.SESSIONS, Recorded.database("sessions.db"), time))
            .clock(time)
            .refresh(new Refresh(Duration.ofMinutes(10), Refresh.Rotation.SLIDING, Duration.ofSeconds(5), false))
            .build();
    Session session = sessions.look((String) tokens.get("access")).orElseThrow();
    assertEquals("u9", session.userId());
    assertEquals(Map.of("tenant", "t9"), session.data());
    // (what the used one was exchanged for is sealed with it)
    Map<String, Object> following = Values.map(tokens.get("following"));
    Tokens again = sessions.refresh((String) tokens.get("used"));
    assertEquals(following.get("access"), again.access());
    assertEquals(following.get("refresh"), again.refresh());
    assertEquals(2, sessions.of("u9").size());
  }

  @Test
  void tablesOfAnotherShapeAreRefused() {
    JdbcDatabase database = Recorded.database("empty.db");
    assertThrows(IllegalArgumentException.class, () -> Users.of(Recorded.SESSIONS, database).build());
    assertThrows(IllegalArgumentException.class, () -> new TableSessions(Recorded.USERS, database));
    Sessions plain = Sessions.in(new TableSessions(Recorded.PLAIN_SESSIONS, database)).build();
    assertTrue(plain.look(plain.start("u", new Sessions.Grant().about("ip", "::1")).access()).isPresent());
    // (it would be a session like any other)
    assertThrows(
        IllegalStateException.class, () -> plain.start("u", new Sessions.Grant().kind("pat").noRefresh()));
  }

  /** Some are invited by a name, as they have no address. */
  @Test
  void aNameIsNotTakenForAnAddress() {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(3, MINUTE));
    for (String invited : List.of("carol", "dan@example.com")) {
      String id = users.invite(invited, "nonce", null, null, Map.of()).id();
      assertTrue(users.chooseUsername(id, "nonce", "new-" + invited.length()));
      assertEquals(invited.contains("@") ? invited : null, users.get(id).values().get("email"));
    }
  }

  /** Also of one who signs in with it, unless the app says otherwise. */
  @Test
  void theAddressIsStoredFromTheStart() {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(3, MINUTE));
    Map<String, Object> none = new HashMap<>();
    none.put("email", null);
    assertEquals("a@x.org", users.signUp("a@x.org", Map.of()).values().get("email"));
    assertNull(users.signUp("b@x.org", none).values().get("email"));
    assertEquals("c@x.org", users.invite("c@x.org", "n", null, null, Map.of()).values().get("email"));
    assertNull(users.invite("d@x.org", "n", null, null, none).values().get("email"));
    assertNull(users.invite("dora", "n", null, null, Map.of()).values().get("email"));
  }

  /** What a sign-up finds when someone else is faster by a moment. */
  @Test
  void aSignUpTellsWhoseTheNameIs() {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(3, MINUTE));
    String mail = "sue@example.com";
    assertEquals(
        UserException.Type.USERNAME_TAKEN,
        refused(
            () ->
                users.signUp(
                    mail,
                    "sue",
                    () -> {
                      users.create("sue", null, Map.of());
                      return Map.of();
                    })));
    // (the name is taken now: the app is not asked for its fields)
    assertEquals(
        UserException.Type.USERNAME_TAKEN,
        refused(() -> users.signUp(mail, "sue", () -> fail("asked for fields"))));
    User<Row> sue = users.signUp(mail, "sue2", Map::of);
    assertEquals("sue2", sue.username());
    assertEquals(mail, sue.values().get("email"));
    assertTrue(sue.unfinishedSignup());
    // (she comes back, and wants another name)
    assertEquals(
        UserException.Type.USERNAME_TAKEN,
        refused(
            () ->
                users.signUp(
                    mail,
                    "sue3",
                    () -> {
                      users.create("sue3", null, Map.of());
                      return Map.of();
                    })));
    assertEquals("sue4", users.signUp(mail, "sue4", Map::of).username());
    assertEquals(mail, users.signUp(mail, mail, Map::of).username());
    assertEquals(sue.id(), users.findByHandle(mail).orElseThrow().id());
    assertTrue(users.maySignUp(mail));
    users.activate(sue.id());
    assertFalse(users.maySignUp(mail));
    assertEquals(
        UserException.Type.ALREADY_EXISTS,
        refused(() -> users.signUp(mail, "sue5", () -> fail("asked for fields"))));
    assertEquals(
        UserException.Type.ALREADY_EXISTS,
        refused(
            () ->
                users.signUp(
                    "tom@example.com",
                    "tom",
                    () -> {
                      users.create("thomas", null, Map.of("email", "tom@example.com"));
                      return Map.of();
                    })));
    assertTrue(users.findByHandle("tom").isEmpty());
  }

  private static Users<Row> users(JdbcDatabase database, Lockout lockout) {
    Users<Row> out =
        Users.of(Recorded.USERS, database)
            .hashes(FAST)
            .lockout(lockout)
            .deviceSecret("x".repeat(32))
            .build();
    return out;
  }

  private static User<Row> ann(Users<Row> users) {
    User<Row> ann = users.create("ann", "right", Map.of("email", "ann@example.com"));
    users.activate(ann.id());
    return users.get(ann.id());
  }

  private static UserException.Type refused(Executable run) {
    return assertThrows(UserException.class, run).type();
  }

  @Test
  void attemptsAreNotForgottenWithATransaction() {
    JdbcDatabase database = Recorded.database("empty.db");
    Users<Row> users = users(database, Lockout.DEFAULT);
    String id = ann(users).id();
    for (Runnable one :
        List.<Runnable>of(
            () -> users.login("ann", "wrong"),
            () -> users.check("ann", "right", Lockout.DEFAULT),
            () -> users.reauthenticate(id, "wrong"),
            () -> users.changePassword(id, "wrong", "next"),
            () -> users.verifyTotp(id, "123456"),
            () -> RecoveryCodes.of(users).check(id, "0000"))) {
      IllegalStateException e =
          assertThrows(
              IllegalStateException.class,
              () ->
                  database.transaction(
                      () -> {
                        one.run();
                        return null;
                      }));
      assertTrue(e.getMessage().contains("@Transactional"));
    }
    // (what does not count may be part of one)
    database.transaction(
        () -> {
          users.setPassword(id, "next");
          return null;
        });
    assertEquals(id, users.login("ANN@example.com".toLowerCase(Locale.ROOT), "next").user().id());
  }

  private static <R> List<R> together(int times, Callable<R> run) throws Exception {
    ExecutorService threads = Executors.newFixedThreadPool(times);
    try {
      List<R> out = new ArrayList<>();
      for (Future<R> one : threads.invokeAll(Collections.nCopies(times, run))) {
        out.add(one.get());
      }
      return out;
    } finally {
      threads.shutdown();
    }
  }

  @Test
  void parallelGuessesDoNotGetPastTheLock() throws Exception {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(5, Duration.ZERO));
    String id = ann(users).id();
    List<UserException.Type> out = together(16, () -> refused(() -> users.login("ann", "wrong")));
    assertEquals(5, out.stream().filter(UserException.Type.INVALID_CREDENTIALS::equals).count(), out.toString());
    assertEquals(11, out.stream().filter(UserException.Type.LOCKED::equals).count(), out.toString());
    assertEquals(UserException.Type.LOCKED, refused(() -> users.login("ann", "right")));
    assertTrue(users.isLocked(users.get(id)));
    users.unlock(id);
    assertTrue(users.login("ann", "right").first());
    assertFalse(users.login("ann", "right").first());
  }

  @Test
  void aRefusedPasswordTellsItsReasonsInTheLanguageOfTheRequest() {
    Users<Row> users =
        Users.of(Recorded.USERS, Recorded.database("empty.db"))
            .rules(PasswordRule.minLength(12), PasswordRule.of("No spaces", "Must not contain spaces", w -> !w.contains(" ")))
            .build();
    UserException refused = assertThrows(UserException.class, () -> users.checkRules("a b"));
    Map<String, Object> entry =
        Map.of(
            "path", "newPassword", "code", "AOOTH_USER_POLICY_VIOLATION", "custom", true,
            "message", refused.getMessage());
    assertEquals(List.of(entry), refused.answer().body(null).get("errors"));
    Translator texts =
        Translator.of(
            "en",
            Map.of(
                "de",
                Map.of("PP_MIN_LENGTH", "Mindestens {min} Zeichen", "AOOTH_USER_POLICY_VIOLATION", "Das geht nicht"),
                "fr", Map.of("AOOTH_USER_POLICY_VIOLATION", "Refusé")));
    // (the reasons are there, and not only that it was refused)
    Map<String, Object> german = refused.answer().body(new Translation(texts, "de"));
    String reasons = "Mindestens 12 Zeichen; Must not contain spaces";
    assertEquals(reasons, german.get("message"));
    assertEquals(reasons, Values.map(((List<?>) german.get("errors")).get(0)).get("message"));
    assertEquals("Refusé", refused.answer().body(new Translation(texts, "fr")).get("message"));
    assertEquals(refused.getMessage(), refused.answer().body(new Translation(texts, "en")).get("message"));
  }

  @Test
  void nobodyHasAnEmptyPassword() {
    JdbcDatabase database = Recorded.database("empty.db");
    Users<Row> users = users(database, new Lockout(50, MINUTE));
    String id = ann(users).id();
    assertEquals(UserException.Type.POLICY_VIOLATION, refused(() -> users.setPassword(id, "")));
    // (one that another program has stored signs nobody in)
    users.update(id, Map.of("password", Map.of("hash", PasswordHashes.DEFAULT.withWork(16, 1, 1).hash(""))));
    assertEquals(UserException.Type.INVALID_CREDENTIALS, refused(() -> users.login("ann", "")));
    assertEquals(UserException.Type.INVALID_CREDENTIALS, refused(() -> users.reauthenticate(id, "")));
  }

  @Test
  void aTokenOfAnotherKindIsNoSession() {
    JdbcDatabase database = Recorded.database("empty.db");
    Sessions sessions =
        Sessions.in(new TableSessions(Recorded.SESSIONS, database)).refresh(Refresh.sliding(MINUTE)).build();
    Tokens tokens = sessions.start("u");
    Rows.of(Recorded.SESSIONS, database).updateMany(Map.of("userId", "u"), Map.of("kind", "magic-link"));
    assertTrue(sessions.look(tokens.access()).isEmpty());
    assertThrows(TokenException.class, () -> sessions.refresh(tokens.refresh()));
    assertTrue(sessions.of("u").isEmpty());
    sessions.revokeAll("u");
    assertEquals(0, Rows.of(Recorded.SESSIONS, database).find(Map.of()).size());
  }

  /** (a TypeScript server keeps one for an app that has not picked up its tokens yet) */
  @Test
  void aReservedSessionEndsWithTheOthers() {
    JdbcDatabase database = Recorded.database("empty.db");
    Rows<?> rows = Rows.of(Recorded.SESSIONS, database);
    Sessions sessions = Sessions.in(new TableSessions(Recorded.SESSIONS, database)).build();
    String reserved = sessions.start("u").access();
    rows.updateMany(Map.of("userId", "u"), Map.of("kind", "reserved"));
    Session here = sessions.look(sessions.start("u").access()).orElseThrow();
    assertTrue(sessions.look(reserved).isEmpty());
    assertEquals(1, sessions.of("u").size());
    assertEquals(0, sessions.endOthers("u", here.sessionId()));
    assertEquals(1, rows.find(Map.of()).size());
  }

  @Test
  void aCodeIsGoodOnce() throws Exception {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(50, MINUTE));
    String id = ann(users).id();
    String secret = Totp.secret();
    users.addFactor(id, new SecondFactor(SecondFactor.TOTP, false, secret));
    assertFalse(users.get(id).hasFactor());
    users.verifyNewTotp(id, Totp.code(secret, Clock.systemUTC()));
    assertTrue(users.get(id).hasFactor());
    assertTrue(users.login("ann", "right").factorDue());
    String code = Totp.code(secret, Clock.systemUTC());
    List<Boolean> out =
        together(
            8,
            () -> {
              try {
                users.verifyTotp(id, code);
                return true;
              } catch (UserException e) {
                assertEquals(UserException.Type.MFA_INVALID, e.type());
                return false;
              }
            });
    assertEquals(1, out.stream().filter(one -> one).count());
  }

  @Test
  void aRecoveryCodeIsGoodOnce() throws Exception {
    Users<Row> users = users(Recorded.database("empty.db"), new Lockout(5, MINUTE));
    RecoveryCodes<Row> codes = RecoveryCodes.of(users);
    String id = ann(users).id();
    assertEquals(UserException.Type.MFA_NOT_CONFIGURED, refused(() -> codes.create(id)));
    users.addFactor(id, new SecondFactor(SecondFactor.EMAIL, true, "ann@example.com"));
    List<String> list = codes.create(id);
    assertEquals(RecoveryCodes.COUNT, Set.copyOf(list).size());
    assertTrue(list.stream().allMatch(one -> one.matches("([0-9A-HJKMNP-TV-Z]{4}-){3}[0-9A-HJKMNP-TV-Z]{4}")));
    assertFalse(users.get(id).values().toString().contains(list.get(0)));
    // (the count of wrong tries starts again with a right one)
    List<Object> out =
        together(
            4,
            () -> {
              try {
                return codes.check(id, list.get(0));
              } catch (UserException e) {
                return e.type();
              }
            });
    assertEquals(1, out.stream().filter(one -> one.equals(RecoveryCodes.COUNT - 1)).count(), out.toString());
    assertEquals(3, out.stream().filter(UserException.Type.MFA_INVALID::equals).count(), out.toString());
    assertEquals(8, codes.check(id, " " + list.get(1).toLowerCase(Locale.ROOT).replace("-", "").replace('0', 'o')));

    for (int i = 0; i < 5; i++) {
      assertEquals(UserException.Type.MFA_INVALID, refused(() -> codes.check(id, list.get(1))));
    }
    assertEquals(UserException.Type.LOCKED, refused(() -> codes.check(id, list.get(2))));
    users.unlock(id);
    // (a second one stands beside it)
    users.addFactor(id, new SecondFactor(SecondFactor.SMS, true, "+31612345678"));
    users.removeFactor(id, SecondFactor.EMAIL);
    assertEquals(8, codes.left(id));
    users.removeFactor(id, SecondFactor.SMS);
    assertEquals(0, codes.left(id));
    assertEquals(UserException.Type.MFA_NOT_CONFIGURED, refused(() -> codes.check(id, list.get(2))));
  }

  @Test
  void trustedDevicesKeepTheirAddress() {
    Users<Row> users = users(Recorded.database("empty.db"), Lockout.DEFAULT);
    String id = ann(users).id();
    Device any = users.trustDevice(id, null, MINUTE, "Phone");
    Device bound = users.trustDevice(id, "10.0.0.1", MINUTE, null);
    assertTrue(users.isTrusted(id, any.token(), null));
    assertTrue(users.isTrusted(id, any.token(), "10.0.0.7"));
    assertTrue(users.isTrusted(id, bound.token(), "10.0.0.1"));
    assertFalse(users.isTrusted(id, bound.token(), "10.0.0.7"));
    assertFalse(users.isTrusted(id, bound.token(), null));
    assertFalse(users.isTrusted(id, users.seeDevice(id, null, MINUTE, null, 5).token(), null));
    assertFalse(any.toString().contains(any.token()));
    users.setPassword(id, "next");
    assertFalse(users.isTrusted(id, any.token(), null));
  }

  // ── Sessions ──────────────────────────────────────────────────────────────

  private static List<SessionStore> stores(JdbcDatabase database) {
    return List.of(new MemorySessions(), new TableSessions(Recorded.SESSIONS, database));
  }

  @Test
  void oneRefreshOfSeveralGivesTheTokens() throws Exception {
    for (SessionStore store : stores(Recorded.database("empty.db"))) {
      Sessions sessions = Sessions.in(store).refresh(Refresh.sliding(MINUTE)).build();
      for (int i = 0; i < 5; i++) {
        String token = sessions.start("u").refresh();
        Set<Tokens> out = new HashSet<>(together(8, () -> sessions.refresh(token)));
        assertEquals(1, out.size());
        assertTrue(sessions.look(out.iterator().next().access()).isPresent());
      }
      assertEquals(5, sessions.of("u").size());
      // (the tokens of those that came too late are gone: two access and two refresh tokens each)
      assertEquals(20, store.of("u").size());
    }
  }

  @Test
  void nothingIsLeftOfASessionThatEnds() throws Exception {
    for (SessionStore store : stores(Recorded.database("empty.db"))) {
      Sessions sessions = Sessions.in(store).refresh(Refresh.sliding(MINUTE)).build();
      for (int i = 0; i < 10; i++) {
        String[] token = {sessions.start("u").refresh()};
        Thread renews =
            new Thread(
                () -> {
                  try {
                    while (true) {
                      token[0] = sessions.refresh(token[0]).refresh();
                    }
                  } catch (TokenException e) {
                    // (over)
                  }
                });
        renews.start();
        Thread.sleep(i);
        sessions.revokeAll("u");
        renews.join();
        assertEquals(List.of(), store.of("u"));
      }
    }
  }

  @Test
  void aStolenTokenEndsItsSession() {
    for (SessionStore store : stores(Recorded.database("empty.db"))) {
      List<String> told = new ArrayList<>();
      Sessions sessions =
          Sessions.in(store)
              .refresh(new Refresh(MINUTE, Refresh.Rotation.ALWAYS, Duration.ZERO, false))
              .onReuse(
                  one -> {
                    told.add(one.userId());
                    throw new IllegalStateException("no mail today");
                  })
              .build();
      Tokens other = sessions.start("u");
      String stolen = sessions.start("u").refresh();
      Tokens next = sessions.refresh(stolen);
      TokenException e = assertThrows(TokenException.class, () -> sessions.refresh(stolen));
      assertEquals(TokenException.Type.REFRESH_REUSE_DETECTED, e.type());
      assertEquals(List.of("u"), told);
      assertTrue(sessions.look(next.access()).isEmpty());
      assertTrue(sessions.look(other.access()).isPresent());
    }
  }

  @Test
  void onlySoManySessions() {
    for (SessionStore store : stores(Recorded.database("empty.db"))) {
      Sessions refusing = Sessions.in(store).refresh(Refresh.sliding(MINUTE)).atMost(2, false).build();
      Tokens first = refusing.start("u");
      refusing.start("u", new Sessions.Grant().kind("pat").noRefresh());
      // (a session has several tokens at times)
      refusing.refresh(first.refresh());
      refusing.start("u");
      assertEquals(
          TokenException.Type.MAX_CONCURRENT_REACHED,
          assertThrows(TokenException.class, () -> refusing.start("u")).type());
      Sessions ending = Sessions.in(store).refresh(Refresh.sliding(MINUTE)).atMost(2, true).build();
      Set<String> before = ending.of("u").stream().map(SessionInfo::sessionId).collect(Collectors.toSet());
      Tokens third = ending.start("u");
      assertEquals(2, ending.of("u").size());
      assertFalse(ending.of("u").stream().allMatch(one -> before.contains(one.sessionId())));
      assertEquals(1, ending.of("u", "pat").size());
      ending.refresh(third.refresh());
    }
  }

  @Test
  void theTableHasNoTokens() {
    JdbcDatabase database = Recorded.database("empty.db");
    Sessions sessions =
        Sessions.in(new TableSessions(Recorded.SESSIONS, database)).refresh(Refresh.sliding(MINUTE)).build();
    Tokens first = sessions.start("u");
    Tokens next = sessions.refresh(first.refresh());
    String all = Rows.of(Recorded.SESSIONS, database).find(Map.of()).stream().map(row -> row.toMap().toString()).collect(Collectors.joining());
    for (String token : List.of(first.access(), first.refresh(), next.access(), next.refresh())) {
      assertFalse(all.contains(token));
      assertFalse(first.toString().contains(token) || next.toString().contains(token));
    }
    for (Row row : Rows.of(Recorded.SESSIONS, database).find(Map.of())) {
      String key = (String) row.toMap().get("token");
      assertTrue(sessions.look(key).isEmpty());
      Sessions migrating =
          Sessions.in(new TableSessions(Recorded.SESSIONS, database)).keys(Sessions.Keys.MIGRATING).build();
      assertTrue(migrating.look(key).isEmpty());
    }
  }

  @Test
  void tokensFromBeforeThereWereHashes() {
    SessionStore store = new MemorySessions();
    String old = "123e4567-e89b-42d3-a456-426614174000";
    long later = System.currentTimeMillis() + 60_000;
    store.put(old, new Credential("u", false, 1, later, "s", null, 0, null, 0, Map.of(), Map.of()));
    assertTrue(Sessions.in(store).build().look(old).isEmpty());
    Sessions sessions = Sessions.in(store).keys(Sessions.Keys.MIGRATING).build();
    assertEquals("s", sessions.look(old).orElseThrow().sessionId());
    assertNotEquals(old, sessions.look(old).orElseThrow().tokenId());
    sessions.revoke(old);
    assertTrue(sessions.look(old).isEmpty());
  }

  @Test
  void aRevokedTokenIsNotRemembered() {
    int[] asked = {0};
    MemorySessions real = new MemorySessions();
    SessionStore store =
        new SessionStore() {
          @Override
          public void put(String key, Credential credential) {
            real.put(key, credential);
          }

          @Override
          public Credential get(String key) {
            asked[0]++;
            return real.get(key);
          }

          @Override
          public boolean rotate(String key, Credential credential) {
            return real.rotate(key, credential);
          }

          @Override
          public void touch(String key, long at) {
            real.touch(key, at);
          }

          @Override
          public void remove(String key) {
            real.remove(key);
          }

          @Override
          public void removeAll(String userId) {
            real.removeAll(userId);
          }

          @Override
          public List<Kept> of(String userId) {
            return real.of(userId);
          }
        };
    Sessions sessions = Sessions.in(store).cache(MINUTE, 2).build();
    String token = sessions.start("u").access();
    for (int i = 0; i < 5; i++) {
      assertTrue(sessions.look(token).isPresent());
    }
    assertEquals(1, asked[0]);
    sessions.revokeAll("u");
    assertTrue(sessions.look(token).isEmpty());
    String other = sessions.start("u").access();
    assertTrue(sessions.look(other).isPresent());
    sessions.endOthers("u", "none");
    assertTrue(sessions.look(other).isEmpty());
    for (int i = 0; i < 9; i++) {
      assertTrue(sessions.look(sessions.start("v").access()).isPresent());
    }
  }

  @Test
  void theLastUseIsWrittenNowAndThen() {
    for (boolean cached : new boolean[] {false, true}) {
      Time time = new Time();
      MemorySessions store = new MemorySessions(time);
      Sessions.Builder set =
          Sessions.in(store)
              .clock(time)
              .accessTime(Duration.ofDays(1))
              .refresh(Refresh.fixed(Duration.ofDays(2)))
              .seen(Sessions.Seen.REQUEST);
      Sessions sessions = (cached ? set.cache(Duration.ofHours(1), 9) : set).build();
      Tokens tokens = sessions.start("u");
      assertEquals(0, lastSeen(sessions));
      long first = time.now;
      long five = Duration.ofMinutes(5).toMillis();
      assertTrue(sessions.look(tokens.access()).isPresent());
      assertEquals(first, lastSeen(sessions));
      time.now = first + five - 1;
      assertTrue(sessions.look(tokens.access()).isPresent());
      assertEquals(first, lastSeen(sessions));
      time.now = first + five;
      assertTrue(sessions.look(tokens.access()).isPresent());
      assertEquals(first + five, lastSeen(sessions));
      time.now += 1;
      assertTrue(sessions.look(tokens.access()).isPresent());
      assertEquals(first + five, lastSeen(sessions));
      sessions.refresh(tokens.refresh());
      assertEquals(time.now, lastSeen(sessions));
    }
    assertThrows(
        IllegalArgumentException.class,
        () -> Sessions.in(new MemorySessions()).seen(Duration.ofMillis(-1)));
  }

  @Test
  void aRequestGoesOnWhenItsUseCannotBeWritten() {
    Time time = new Time();
    MemorySessions real = new MemorySessions(time);
    boolean[] down = {true};
    SessionStore store =
        (SessionStore)
            java.lang.reflect.Proxy.newProxyInstance(
                SessionStore.class.getClassLoader(),
                new Class<?>[] {SessionStore.class},
                (self, method, args) -> {
                  if (down[0] && method.getName().equals("touch")) {
                    throw new IllegalStateException("read-only");
                  }
                  return method.invoke(real, args);
                });
    Sessions sessions = Sessions.in(store).clock(time).seen(Sessions.Seen.REQUEST).build();
    String token = sessions.start("u").access();
    assertTrue(sessions.look(token).isPresent());
    assertTrue(sessions.look(token).isPresent());
    assertEquals(0, lastSeen(sessions));
    down[0] = false;
    assertTrue(sessions.look(token).isPresent());
    assertEquals(time.now, lastSeen(sessions));
  }

  private static long lastSeen(Sessions sessions) {
    return sessions.of("u").get(0).lastSeenAt();
  }

  @Test
  void rowsThatAreOverAreRemoved() {
    Time time = new Time();
    TableSessions store = new TableSessions(Recorded.SESSIONS, Recorded.database("empty.db"), time);
    Sessions sessions = Sessions.in(store).clock(time).build();
    sessions.start("u");
    assertEquals(0, store.removeOver());
    time.now += Duration.ofHours(1).toMillis();
    assertEquals(1, store.removeOver());
  }

  @Test
  void rowsThatAreLongOverGoByThemselves() {
    Time time = new Time();
    JdbcDatabase database = Recorded.database("empty.db");
    Rows<?> rows = Rows.of(Recorded.SESSIONS, database);
    TableSessions quiet = new TableSessions(Recorded.SESSIONS, database, time).keepOverForGood();
    long day = Duration.ofDays(1).toMillis();
    Runnable fill =
        () -> {
          rows.removeMany(Map.of());
          quiet.put("1 long ago", ends(time.now - 30 * day));
          quiet.put("2 a day ago", ends(time.now - day));
          quiet.put("3 less than a day ago", ends(time.now - day + 1));
          quiet.put("4 live", ends(time.now + 1));
        };

    // With the first new token, and every hundredth
    fill.run();
    TableSessions store = new TableSessions(Recorded.SESSIONS, database, time);
    store.put("new 1", ends(time.now + day));
    assertEquals(List.of("3 less than a day ago", "4 live", "new 1"), keys(rows));
    quiet.put("0 old", ends(time.now - 2 * day));
    for (int i = 2; i <= 100; i++) {
      store.put("new " + i, ends(time.now + day));
    }
    assertTrue(keys(rows).contains("0 old"));
    store.put("new 101", ends(time.now + day));
    assertFalse(keys(rows).contains("0 old"));
    assertEquals(103, rows.count(Map.of()));

    // Another time
    fill.run();
    TableSessions week = new TableSessions(Recorded.SESSIONS, database, time).keepOver(Duration.ofDays(7));
    week.put("new", ends(time.now + day));
    assertEquals(List.of("2 a day ago", "3 less than a day ago", "4 live", "new"), keys(rows));
    assertThrows(IllegalArgumentException.class, () -> week.keepOver(Duration.ofMillis(-1)));

    // Not in a transaction of the app: the next one outside of it makes up for that
    fill.run();
    TableSessions waits = new TableSessions(Recorded.SESSIONS, database, time);
    database.transaction(
        () -> {
          waits.put("new 1", ends(time.now + day));
          return null;
        });
    assertEquals(5, rows.count(Map.of()));
    waits.put("new 2", ends(time.now + day));
    assertEquals(List.of("3 less than a day ago", "4 live", "new 1", "new 2"), keys(rows));

    // Some at a time
    rows.removeMany(Map.of());
    database.transaction(
        () -> {
          for (int i = 0; i < 520; i++) {
            quiet.put("old " + i, ends(time.now - 2 * day));
          }
          return null;
        });
    new TableSessions(Recorded.SESSIONS, database, time).put("new", ends(time.now + day));
    assertEquals(21, rows.count(Map.of()));
  }

  private static Credential ends(long at) {
    return new Credential("u", false, at - 1000, at, "s", null, 0, null, 0, Map.of(), Map.of());
  }

  private static List<Object> keys(Rows<?> rows) {
    return rows.find(Map.of(), Take.ALL.by("token")).stream().map(row -> row.toMap().get("token")).toList();
  }
}
