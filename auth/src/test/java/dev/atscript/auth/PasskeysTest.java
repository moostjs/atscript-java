package dev.atscript.auth;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import dev.atscript.auth.Recorded.Row;
import dev.atscript.auth.Recorded.Time;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/** Passkeys are checked and kept as in {@code @aooth/user}: {@code conformance/passkeys.ts} recorded it. */
class PasskeysTest {
  private final Time time = new Time();
  private final Map<String, Long> used = new ConcurrentHashMap<>();
  private final Users<Row> users =
      Users.of(Recorded.USERS, Recorded.database("empty.db"))
          .hashes(PasswordHashes.DEFAULT.withWork(16, 1, 1))
          .deviceSecret("x".repeat(32))
          .clock(time)
          .build();

  private static PasskeySite site(Object value) {
    Map<String, Object> map = Values.map(value);
    return new PasskeySite(
        (String) map.get("rpId"),
        (String) map.get("rpName"),
        ((List<?>) map.get("origins")).stream().map(String.class::cast).toList());
  }

  private Passkeys<Row> passkeys(PasskeySite site) {
    return Passkeys.of(users, site, (key, kept) -> used.merge(key, 1L, Long::sum));
  }

  private static PasskeyChallenge challenge(Object value) {
    if (value == null) {
      return null;
    }
    Map<String, Object> map = new HashMap<>(Values.map(value));
    map.put("purpose", ((String) map.get("purpose")).toUpperCase(java.util.Locale.ROOT));
    return PasskeyChallenge.of(map);
  }

  /** (the order of the fields does not matter, nor whether nothing is null or left out) */
  private static Object sorted(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new TreeMap<>();
      map.forEach(
          (key, item) -> {
            if (item != null) {
              out.put((String) key, sorted(item));
            }
          });
      return out;
    }
    return value instanceof List<?> list ? list.stream().map(PasskeysTest::sorted).toList() : value;
  }

  private static String text(Object value) {
    return AtJson.write(sorted(value));
  }

  private static Map<String, Object> told(Passkey passkey) {
    return Values.of(
        "id", passkey.id(),
        "name", passkey.name(),
        "createdAt", passkey.createdAt(),
        "lastUsedAt", passkey.lastUsedAt() == 0 ? null : passkey.lastUsedAt(),
        "synced", passkey.synced());
  }

  private static Map<String, Object> told(PasskeySignIn<Row> signIn) {
    return Values.of(
        "id", signIn.user().id(),
        "first", signIn.first(),
        "passkey", told(signIn.passkey()),
        "counterWentBack", signIn.counterWentBack());
  }

  private Object run(Passkeys<Row> passkeys, String op, String id, Map<String, Object> given) {
    String passkey = (String) given.get("passkey");
    Object name = given.get("name");
    switch (op) {
      case "create":
        Map<String, Object> fields = Values.of("id", id);
        if (given.get("account") != null) {
          fields.put("account", given.get("account"));
        }
        users.create((String) name, (String) given.get("password"), fields);
        return id;
      case "add":
        return told(
            passkeys.add(
                id, given.get("response"), challenge(given.get("challenge")), name instanceof String text ? text : null));
      case "signIn":
        return told(passkeys.signIn(given.get("response"), challenge(given.get("challenge"))));
      case "check":
        return told(passkeys.check(given.get("response"), challenge(given.get("challenge"))));
      case "rename":
        passkeys.rename(id, passkey, (String) name);
        return null;
      case "remove":
        return passkeys.remove(id, passkey, Values.is(given.get("other")), user -> given.get("mayNot") == null);
      case "list":
        return passkeys.of(id).stream().map(PasskeysTest::told).toList();
      case "proof":
        return passkeys.proofOptions(id).options().get("allowCredentials");
      case "addOptions":
        passkeys.addOptions(id);
        return null;
      case "first":
        users.setDefaultFactor(id, (String) name);
        return null;
      case "activate":
        users.activate(id);
        return null;
      case "deactivate":
        users.deactivate(id);
        return null;
      case "lock":
        users.lock(id, "because", Duration.ofMillis(Values.number(given.get("time"))));
        return null;
      case "unlock":
        users.unlock(id);
        return null;
      case "invite":
        users.update(
            id,
            Map.of(
                "account",
                Values.of(
                    "active", false, "locked", false, "lockReason", "", "lockEnds", 0, "failedLoginAttempts", 0,
                    "lastLogin", 0, "pendingInvitation", true, "inviteNonce", "n1")));
        return null;
      case "refreshInvitation":
        return users.refreshInvitation(
            id, Values.of("account", Values.of("inviteNonce", given.get("nonce"))));
      case "factor":
        users.addFactor(id, new SecondFactor("email", true, "a@example.com"));
        return null;
      case "noFactor":
        users.removeFactor(id, "email");
        return null;
      case "trust":
        users.trustDevice(id, null, Duration.ofMillis(1_000_000_000), null);
        return null;
      default:
        throw new IllegalArgumentException(op);
    }
  }

  @Test
  void answersAreTakenAndRefusedAsInTheTypeScriptLibrary() {
    Map<String, Object> data = Recorded.json("passkeys.json");
    List<Passkeys<Row>> services =
        ((List<?>) data.get("sites")).stream().map(one -> passkeys(site(one))).toList();
    List<String> differences = new ArrayList<>();
    Map<String, Object> rows = new HashMap<>();
    int right = 0;
    int refused = 0;
    List<?> steps = (List<?>) data.get("steps");
    for (int i = 0; i < steps.size(); i++) {
      List<?> step = (List<?>) steps.get(i);
      String op = (String) step.get(0);
      String id = (String) step.get(3);
      time.now = Values.number(step.get(2));
      Map<String, Object> given = Values.map(step.get(4));
      Object got;
      try {
        got = Values.of("ok", run(services.get((int) Values.number(step.get(1))), op, id, given));
        right++;
      } catch (UserException e) {
        got = Values.of("error", e.type().name(), "details", e.details());
        refused++;
      }
      if (step.size() > 6) {
        rows.put(id, step.get(6));
      }
      Map<String, Object> user = users.find(id).map(User::values).orElse(Map.of());
      Object kept =
          Values.of(
              "passkeys", user.get("passkeys"),
              "devices", Values.maps(user.get("trustedDevices")).size(),
              "account", user.get("account"),
              "mfa", user.get("mfa"));
      String expected = text(step.get(5)) + text(rows.get(id));
      if (!expected.equals(text(got) + text(kept))) {
        differences.add(i + " " + op + "\n  expected " + expected + "\n  got      " + text(got) + text(kept));
      }
    }
    assertEquals(
        "0 differ\n",
        differences.size() + " differ\n" + String.join("\n", differences.subList(0, Math.min(4, differences.size()))));
    assertTrue(right > 500 && refused > 800, right + " " + refused);
  }

  @Test
  void theOptionsAreThoseOfTheTypeScriptLibrary() {
    Map<String, Object> data = Recorded.json("passkeys.json");
    Passkeys<Row> passkeys = passkeys(site(((List<?>) data.get("sites")).get(0)));
    Map<String, Object> shape = Values.map(data.get("shape"));
    String id = (String) shape.get("id");
    time.now = Values.number(shape.get("now"));
    users.create("user10", null, Values.of("id", id));
    List<?> stored =
        ((List<?>) data.get("steps"))
            .stream()
                .map(step -> (List<?>) step)
                .filter(step -> step.get(3).equals(id) && step.size() > 6)
                .reduce((a, b) -> b)
                .map(step -> (List<?>) Values.map(step.get(6)).get("passkeys"))
                .orElseThrow();
    users.update(id, Values.of("passkeys", stored));

    PasskeyRequest add = passkeys.addOptions(id);
    assertEquals(43, add.challenge().value().length());
    assertEquals(add.challenge().value(), add.options().get("challenge"));
    assertEquals(text(shape.get("options")), text(Values.with(add.options(), "challenge", "")));
    Map<String, Object> kept = add.challenge().toMap();
    assertEquals(add.challenge(), PasskeyChallenge.of(kept));
    kept.remove("value");
    kept.put("purpose", "add");
    assertEquals(text(shape.get("kept")), text(kept));
    assertEquals(text(shape.get("proof")), text(Values.with(passkeys.proofOptions(id).options(), "challenge", "")));
    PasskeyRequest form = passkeys.signInOptions();
    assertEquals(text(shape.get("form")), text(Values.with(form.options(), "challenge", "")));
    assertNull(form.challenge().userId());
  }

  /** One of the recorded answers that were right, on a user of its own. */
  private List<Object> right(String op, int nth) {
    return ((List<?>) Recorded.json("passkeys.json").get("steps"))
        .stream()
            .map(step -> (List<?>) step)
            .filter(step -> step.get(0).equals(op) && Values.map(step.get(5)).containsKey("ok"))
            .skip(nth)
            .findFirst()
            .<List<Object>>map(ArrayList::new)
            .orElseThrow();
  }

  @Test
  void ofSeveralAnswersAtOnceEachCountsOnce() throws Exception {
    Passkeys<Row> passkeys = passkeys(site(((List<?>) Recorded.json("passkeys.json").get("sites")).get(0)));
    String id = (String) right("add", 0).get(3);
    users.create("user10", null, Values.of("id", id));
    users.activate(id);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      // Three passkeys at the same time are all there afterwards.
      List<Future<Passkey>> adds = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
        Map<String, Object> given = Values.map(right("add", i).get(4));
        adds.add(pool.submit(() -> passkeys.add(id, given.get("response"), challenge(given.get("challenge")), "x")));
      }
      for (Future<Passkey> one : adds) {
        one.get();
      }
      assertEquals(3, passkeys.of(id).size());

      // The same answer from eight sides lets one in.
      Map<String, Object> given = Values.map(right("signIn", 0).get(4));
      List<Future<Boolean>> signIns = new ArrayList<>();
      for (int i = 0; i < 8; i++) {
        signIns.add(
            pool.submit(
                () -> {
                  try {
                    passkeys.signIn(given.get("response"), challenge(given.get("challenge")));
                    return true;
                  } catch (UserException e) {
                    assertEquals(UserException.Type.PASSKEY_EXPIRED, e.type());
                    return false;
                  }
                }));
      }
      int in = 0;
      for (Future<Boolean> one : signIns) {
        in += one.get() ? 1 : 0;
      }
      assertEquals(1, in);
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void aSiteThatCouldNeverMatchIsRefusedAtTheStart() {
    List<String> good = List.of("https://shop.example");
    new PasskeySite("localhost", "Shop", List.of("http://localhost:8080", "http://127.0.0.1:8080"));
    new PasskeySite("shop.example", "Shop", List.of("https://a.shop.example:8443", "android:apk-key-hash:7d_-0"));
    for (String rpId :
        Arrays.asList(
            null, "", "https://shop.example", "shop.example:443", "Shop.example", "shop.example.", ".shop.example",
            "shop..example", "*.example", "127.0.0.1", "1.0x7f", "[::1]", "a b", "münchen.example")) {
      assertThrows(IllegalArgumentException.class, () -> new PasskeySite(rpId, "Shop", good), rpId);
    }
    for (String origin :
        List.of(
            "", "shop.example", "https://shop.example/", "https://shop.example:443", "http://shop.example:80",
            "https://Shop.example", "https://*.shop.example", "HTTPS://shop.example", "https://shop.example/a",
            "https://shop.example ", "https://", "https:shop.example", "https://shop.example:08443")) {
      assertThrows(
          IllegalArgumentException.class, () -> new PasskeySite("shop.example", "Shop", List.of(origin)), origin);
    }
    assertThrows(IllegalArgumentException.class, () -> new PasskeySite("shop.example", "", good));
    assertThrows(IllegalArgumentException.class, () -> new PasskeySite("shop.example", "Shop", List.of()));
  }

  // ── CBOR ──────────────────────────────────────────────────────────────────

  private static Object cbor(String hex) {
    return Cbor.read(HexFormat.of().parseHex(hex.replace(" ", "")));
  }

  @Test
  void cborIsRead() {
    assertEquals(0L, cbor("00"));
    assertEquals(24L, cbor("18 18"));
    assertEquals(1000L, cbor("19 03e8"));
    assertEquals(1_000_000L, cbor("1a 000f4240"));
    assertEquals(4_294_967_295L, cbor("1a ffffffff"));
    assertEquals((1L << 53) - 1, cbor("1b 001fffffffffffff"));
    assertEquals(-1L, cbor("20"));
    assertEquals(-257L, cbor("39 0100"));
    assertEquals(false, cbor("f4"));
    assertEquals(true, cbor("f5"));
    assertNull(cbor("f6"));
    assertEquals("", cbor("60"));
    assertEquals("水", cbor("63 e6b0b4"));
    assertEquals(List.of(1L, List.of(2L, 3L)), cbor("82 01 82 02 03"));
    assertEquals(Map.of(1L, 2L, "a", List.of()), cbor("a2 01 02 61 61 80"));
    assertArrayEquals(new byte[] {1, 2, 3}, (byte[]) cbor("43 010203"));
    assertTrue(cbor("81".repeat(8) + "00") instanceof List);
  }

  @Test
  void cborThatIsNotOfPasskeysIsRefused() {
    for (String wrong :
        List.of(
            "", "00 00", "19 03", "43 0102", "5b 0000ffffffffffff 00", "5b ffffffffffffffff 00", "82 01", "9a ffffffff",
            "9b 001fffffffffffff", "a1 01", "1b 0020000000000000", "1b 8000000000000000", "5f 41 00 ff", "7f 61 61 ff",
            "9f 01 ff", "bf 01 02 ff", "ff", "1c", "1f", "a2 01 02 01 03", "a1 80 01", "a1 41 00 01", "a1 f6 01",
            "61 ff", "63 eda080", "c0 00", "f7", "f8 20", "f9 3c00", "fb 3ff0000000000000", "81".repeat(9) + "00",
            "81".repeat(100_000) + "00")) {
      UserException e = assertThrows(UserException.class, () -> cbor(wrong), wrong);
      assertEquals(Map.of("reason", "format"), e.details());
    }
  }

  /** An answer comes from anybody: whatever is in it, it ends with the refusal and with no other error. */
  @Test
  void anyBytesAreReadOrRefused() {
    Random random = new Random(20261226);
    byte[] good =
        HexFormat.of().parseHex("a363666d74646e6f6e656761747453746d74a16361c67263787563815820" + "01".repeat(32)
            + "6861757468446174615820" + "07".repeat(32));
    int read = 0;
    for (int i = 0; i < 60_000; i++) {
      byte[] bytes;
      if (i % 2 == 1) {
        bytes = new byte[random.nextInt(24)];
        random.nextBytes(bytes);
      } else {
        bytes = Arrays.copyOf(good, random.nextInt(4) > 0 ? good.length : 1 + random.nextInt(good.length - 1));
        for (int n = random.nextInt(3); n >= 0; n--) {
          bytes[random.nextInt(bytes.length)] = (byte) random.nextInt();
        }
      }
      try {
        Cbor.read(bytes);
        read++;
      } catch (UserException e) {
        assertEquals(UserException.Type.PASSKEY_INVALID, e.type());
      }
    }
    assertTrue(read > 100);
  }
}
