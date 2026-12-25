package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Sealed values against those the TypeScript server made. */
class FieldCipherTest {
  private static Map<String, Object> golden() throws Exception {
    return Values.object(
        AtJson.parse(Files.readString(Path.of("../conformance/golden/encryption.json"))));
  }

  @Test
  void readsWhatTheTypeScriptServerSealed() throws Exception {
    Map<String, Object> golden = golden();
    Map<String, Object> keys = Values.object(golden.get("keys"));
    FieldCipher cipher = new FieldCipher("hex", keys);
    List<?> sealed = (List<?>) golden.get("sealed");
    assertTrue(sealed.size() > 100);
    for (Object raw : sealed) {
      List<?> entry = (List<?>) raw;
      assertEquals(
          AtJson.write(entry.get(1)), AtJson.write(cipher.open("t", "f", entry.get(2))));
      // (with keys that are asked for, too)
      assertEquals(
          AtJson.write(entry.get(1)),
          AtJson.write(new FieldCipher("x", keys::get).open("t", "f", entry.get(2))));
    }
  }

  @Test
  void sealsAnewEachTime() throws Exception {
    FieldCipher cipher = new FieldCipher("text", Values.object(golden().get("keys")));
    String one = cipher.seal(Map.of("a", List.of(1L, "é")));
    String other = cipher.seal(Map.of("a", List.of(1L, "é")));
    assertNotEquals(one, other);
    assertTrue(one.startsWith("aes1$text$") && FieldCipher.sealed(one), one);
    assertEquals(cipher.open("t", "f", one), cipher.open("t", "f", other));
  }

  @Test
  void refusesWhatWasChanged() throws Exception {
    Map<String, Object> golden = golden();
    FieldCipher cipher = new FieldCipher("hex", Values.object(golden.get("keys")));
    for (Object raw : (List<?>) golden.get("broken")) {
      List<?> entry = (List<?>) raw;
      Map<String, Object> expected = Values.object(entry.get(1));
      if (expected.containsKey("value")) {
        // (the other name of a key with the same bytes)
        assertEquals(expected.get("value"), cipher.open("vaults", "pin", entry.get(0)));
        continue;
      }
      RequestException refused =
          assertThrows(
              RequestException.class, () -> cipher.open("vaults", "pin", entry.get(0)), () -> "" + entry);
      assertEquals(expected.get("message"), refused.getMessage());
      assertEquals(expected.get("code"), refused.body().get("code"));
      // (a client learns neither the field nor the key)
      assertEquals(500, refused.status());
      assertFalse(refused.body().toString().contains("vaults"), () -> "" + refused.body());
    }
    for (Object raw : (List<?>) golden.get("plain")) {
      List<?> entry = (List<?>) raw;
      assertEquals(entry.get(1), FieldCipher.sealed(entry.get(0)), () -> "" + entry);
    }
  }

  @Test
  void readsPlainValuesOnlyWhenTold() throws Exception {
    FieldCipher cipher = new FieldCipher("hex", Values.object(golden().get("keys")));
    assertEquals(
        "ENC_NOT_ENCRYPTED",
        assertThrows(RequestException.class, () -> cipher.open("t", "f", "plain")).body().get("code"));
    assertEquals("plain", cipher.readingPlainValues().open("t", "f", "plain"));
  }

  @Test
  void refusesKeysThatAreNone() {
    List<Map<String, ?>> wrong = new ArrayList<>();
    wrong.add(Map.of("k", "short"));
    wrong.add(Map.of("k", new byte[16]));
    wrong.add(Map.of("k", 5));
    wrong.add(Map.of("other", new byte[32]));
    wrong.add(Map.of("k", new byte[32], "a b", new byte[32]));
    for (Map<String, ?> keys : wrong) {
      String told =
          assertThrows(IllegalArgumentException.class, () -> new FieldCipher("k", keys)).getMessage();
      assertFalse(told.contains("short\""), told);
    }
    assertThrows(
        IllegalArgumentException.class, () -> new FieldCipher("a$b", Map.of("a$b", new byte[32])));
  }
}
