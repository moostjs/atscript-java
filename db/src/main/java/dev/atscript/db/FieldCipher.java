package dev.atscript.db;

import dev.atscript.AtJson;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Seals the values of {@code @db.encrypted} fields: the database keeps texts nobody can read or change
 * unnoticed without the key (AES-256-GCM). They are the same as those of the TypeScript server, so
 * both can work on one database with the same keys.
 *
 * <p>Each text names its key. New values get the key named first; keep the others for as long as
 * there are values sealed with them.
 */
public final class FieldCipher {
  private static final System.Logger LOG = System.getLogger(FieldCipher.class.getName());

  private static final String VERSION = "aes1";
  private static final String ALGORITHM = "AES/GCM/NoPadding";
  private static final int KEY_BYTES = 32;
  private static final int IV_BYTES = 12;
  private static final int TAG_BYTES = 16;
  private static final Pattern SEALED =
      Pattern.compile("aes1\\$[\\w.-]+\\$[\\w-]+\\$[\\w-]+\\$[\\w-]+");
  private static final Pattern KEY_ID = Pattern.compile("[\\w.-]+");
  private static final Pattern HEX = Pattern.compile("[0-9a-fA-F]{64}");
  private static final Pattern BASE64 = Pattern.compile("[\\w+/-]+={0,2}");
  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Base64.Encoder TO_TEXT = Base64.getUrlEncoder().withoutPadding();

  private final String keyId;
  private final Function<String, ?> source;
  private final Map<String, SecretKeySpec> keys = new ConcurrentHashMap<>();
  private final boolean readsPlain;

  /** Makes the number that is never used twice with a key, of the bytes to seal. */
  private final UnaryOperator<byte[]> ivs;

  /**
   * @param keyId names the key for new values
   * @param keys the keys by their names, of letters, digits, {@code _}, {@code .} and {@code -}: 32
   *     bytes, or a text for them in hex, in base64 or of 32 characters
   * @throws IllegalArgumentException for a key that is none, or when the first one is missing
   */
  public FieldCipher(String keyId, Map<String, ?> keys) {
    this(keyId, keys::get, false, FieldCipher::random);
    for (Map.Entry<String, ?> entry : keys.entrySet()) {
      checkId(entry.getKey());
      this.keys.put(entry.getKey(), key(entry.getKey(), entry.getValue()));
    }
    if (!keys.containsKey(keyId)) {
      throw new IllegalArgumentException("There is no encryption key \"" + keyId + "\"");
    }
  }

  /**
   * Keys from elsewhere, such as a vault: {@code keys} is asked for each once, the first time it is
   * needed.
   */
  public FieldCipher(String keyId, Function<String, ?> keys) {
    this(keyId, keys, false, FieldCipher::random);
  }

  private FieldCipher(
      String keyId, Function<String, ?> source, boolean readsPlain, UnaryOperator<byte[]> ivs) {
    checkId(keyId);
    this.keyId = keyId;
    this.source = source;
    this.readsPlain = readsPlain;
    this.ivs = ivs;
  }

  /**
   * One that gives values the database has unsealed as they are, instead of refusing to read them:
   * for a field that became {@code @db.encrypted} later. They are sealed when they are written next.
   */
  public FieldCipher readingPlainValues() {
    return copy(true, ivs);
  }

  /** For tests, which compare what is written. */
  FieldCipher with(UnaryOperator<byte[]> ivs) {
    return copy(readsPlain, ivs);
  }

  private FieldCipher copy(boolean readsPlain, UnaryOperator<byte[]> ivs) {
    FieldCipher out = new FieldCipher(keyId, source, readsPlain, ivs);
    out.keys.putAll(keys);
    return out;
  }

  private static byte[] random(byte[] value) {
    byte[] out = new byte[IV_BYTES];
    RANDOM.nextBytes(out);
    return out;
  }

  // ── Keys ──────────────────────────────────────────────────────────────────

  private static void checkId(String id) {
    if (id == null || !KEY_ID.matcher(id).matches()) {
      throw new IllegalArgumentException(
          "\"" + id + "\" is no name of an encryption key: it takes A-Z, a-z, 0-9, _, . and -");
    }
  }

  private SecretKeySpec key(String id) {
    return keys.computeIfAbsent(id, name -> key(name, source.apply(name)));
  }

  private static SecretKeySpec key(String id, Object material) {
    byte[] bytes = material instanceof byte[] given ? given : null;
    if (material instanceof String text) {
      bytes = HEX.matcher(text).matches() ? HexFormat.of().parseHex(text) : ofBase64(text);
      if (bytes == null || bytes.length != KEY_BYTES) {
        bytes = text.getBytes(StandardCharsets.UTF_8);
      }
    }
    if (bytes == null || bytes.length != KEY_BYTES) {
      // (never the key itself, nor anything of it)
      throw new IllegalArgumentException(
          "The encryption key \"" + id + "\" is not " + KEY_BYTES
              + " bytes, or a text for them in hex or base64");
    }
    return new SecretKeySpec(bytes, "AES");
  }

  private static byte[] ofBase64(String text) {
    if (!BASE64.matcher(text).matches()) {
      return null;
    }
    try {
      return Base64.getUrlDecoder()
          .decode(text.replace('+', '-').replace('/', '_').replace("=", ""));
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  // ── Values ────────────────────────────────────────────────────────────────

  static boolean sealed(Object cell) {
    return cell instanceof String text && SEALED.matcher(text).matches();
  }

  /** A value as the database is to keep it. */
  String seal(Object value) {
    byte[] plain = AtJson.write(value).getBytes(StandardCharsets.UTF_8);
    byte[] iv = ivs.apply(plain);
    byte[] made = run(Cipher.ENCRYPT_MODE, key(keyId), iv, plain);
    int end = made.length - TAG_BYTES;
    return String.join(
        "$",
        VERSION,
        keyId,
        TO_TEXT.encodeToString(iv),
        TO_TEXT.encodeToString(Arrays.copyOfRange(made, end, made.length)),
        TO_TEXT.encodeToString(Arrays.copyOf(made, end)));
  }

  private static byte[] run(int mode, SecretKeySpec key, byte[] iv, byte[] in) {
    try {
      Cipher cipher = Cipher.getInstance(ALGORITHM);
      cipher.init(mode, key, new GCMParameterSpec(TAG_BYTES * 8, iv));
      return cipher.doFinal(in);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Puts the values the database keeps sealed in their place among the cells of some rows. */
  void open(AtTable table, List<AtColumn> columns, List<Object[]> rows) {
    for (int i = 0; i < columns.size(); i++) {
      if (!columns.get(i).encrypted()) {
        continue;
      }
      String path = columns.get(i).path();
      for (Object[] cells : rows) {
        if (cells[i] != null) {
          cells[i] = open(table.name(), path, cells[i]);
        }
      }
    }
  }

  Object open(String table, String path, Object cell) {
    if (!sealed(cell)) {
      if (readsPlain) {
        return cell;
      }
      throw unreadable(
          "Field \"" + path + "\" on \"" + table + "\" holds a non-encrypted value while"
              + " @db.encrypted is declared — set encryption.onUnencrypted: 'passthrough' to read"
              + " legacy plaintext during a migration window",
          "A stored value is not encrypted",
          "ENC_NOT_ENCRYPTED");
    }
    String[] parts = ((String) cell).split("\\$");
    SecretKeySpec key;
    try {
      key = key(parts[1]);
    } catch (RuntimeException e) {
      throw failed(table, path, parts[1], "unknown encryption key \"" + parts[1] + "\"");
    }
    try {
      byte[] iv = Base64.getUrlDecoder().decode(parts[2]);
      byte[] tag = Base64.getUrlDecoder().decode(parts[3]);
      byte[] text = Base64.getUrlDecoder().decode(parts[4]);
      if (iv.length == IV_BYTES && tag.length == TAG_BYTES) {
        byte[] all = Arrays.copyOf(text, text.length + TAG_BYTES);
        System.arraycopy(tag, 0, all, text.length, TAG_BYTES);
        return AtJson.parse(
            new String(run(Cipher.DECRYPT_MODE, key, iv, all), StandardCharsets.UTF_8));
      }
    } catch (IllegalArgumentException | IllegalStateException e) {
      // (told below)
    }
    throw failed(table, path, parts[1], "authentication failed or corrupted ciphertext");
  }

  private static RequestException failed(String table, String path, String key, String reason) {
    return unreadable(
        "Decryption failed on " + table + "." + path + " (keyId: " + key + "): " + reason,
        "A stored value could not be decrypted",
        "ENC_DECRYPT_FAILED");
  }

  /** (which field it is, and which key, is only for the log) */
  private static RequestException unreadable(String message, String told, String code) {
    LOG.log(System.Logger.Level.ERROR, message);
    return RequestException.unreadable(message, told, code);
  }

  /** Why the sealed fields of a table cannot be used with a database, or null. */
  static String problem(AtTable table, Database database) {
    return table.sealed() && database.cipher() == null
        ? table.name() + " has @db.encrypted fields, but the database has no FieldCipher with keys"
        : null;
  }
}
