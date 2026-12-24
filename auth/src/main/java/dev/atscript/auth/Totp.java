package dev.atscript.auth;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** The codes of authenticator apps: RFC 6238 with SHA-1, six digits and 30 seconds, as those apps have it. */
public final class Totp {
  private static final String LETTERS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
  private static final int PERIOD = 30;

  /** How many codes before and after the current one are taken: clocks differ. */
  private static final int NEAR = 1;

  private static final SecureRandom RANDOM = new SecureRandom();

  private Totp() {}

  /** A new secret, as an authenticator app takes it. */
  public static String secret() {
    byte[] bytes = new byte[20];
    RANDOM.nextBytes(bytes);
    StringBuilder out = new StringBuilder();
    int value = 0;
    int bits = 0;
    for (byte one : bytes) {
      value = value << 8 | one & 255;
      bits += 8;
      for (; bits >= 5; bits -= 5) {
        out.append(LETTERS.charAt(value >>> bits - 5 & 31));
      }
    }
    return out.toString();
  }

  /**
   * The address in the QR code an authenticator app reads.
   *
   * @param issuer the name of the app
   * @param account what the user knows the account by, as their email address
   */
  public static String uri(String secret, String issuer, String account) {
    String by = encoded(issuer);
    return "otpauth://totp/" + by + ":" + encoded(account) + "?secret=" + secret + "&issuer=" + by
        + "&algorithm=SHA1&digits=6&period=" + PERIOD;
  }

  /** As {@code encodeURIComponent} does. */
  private static String encoded(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8)
        .replace("+", "%20")
        .replace("%21", "!")
        .replace("%27", "'")
        .replace("%28", "(")
        .replace("%29", ")")
        .replace("%7E", "~");
  }

  /** The code of this moment. */
  public static String code(String secret, Clock clock) {
    return code(key(secret), counter(clock));
  }

  /** Whether a code is one of this moment, for an app that is being set up. */
  public static boolean matches(String secret, String code, Clock clock) {
    return matching(secret, code, clock) != null;
  }

  private static long counter(Clock clock) {
    return Math.floorDiv(clock.millis(), PERIOD * 1000L);
  }

  /** The number of the 30 seconds a code is for, or null where it is wrong: each counts once only. */
  static Long matching(String secret, String code, Clock clock) {
    if (code == null || code.length() != 6) {
      return null;
    }
    byte[] key = key(secret);
    byte[] sent = code.getBytes(StandardCharsets.UTF_8);
    long now = counter(clock);
    Long out = null;
    for (long one = now - NEAR; one <= now + NEAR; one++) {
      if (MessageDigest.isEqual(code(key, one).getBytes(StandardCharsets.UTF_8), sent)) {
        out = one;
      }
    }
    return out;
  }

  private static String code(byte[] key, long counter) {
    try {
      Mac mac = Mac.getInstance("HmacSHA1");
      // (a secret of no letters is none, and yet no reason to fail)
      mac.init(new SecretKeySpec(key.length == 0 ? new byte[1] : key, "HmacSHA1"));
      byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());
      int value = ByteBuffer.wrap(hash).getInt(hash[hash.length - 1] & 15) & Integer.MAX_VALUE;
      return String.format(Locale.ROOT, "%06d", value % 1_000_000);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] key(String secret) {
    String letters = secret.toUpperCase(Locale.ROOT).replaceAll("=+$", "");
    byte[] out = new byte[letters.length() * 5 / 8];
    int value = 0;
    int bits = 0;
    int size = 0;
    for (int i = 0; i < letters.length(); i++) {
      int digit = LETTERS.indexOf(letters.charAt(i));
      if (digit < 0) {
        continue;
      }
      value = value << 5 | digit;
      bits += 5;
      if (bits >= 8) {
        bits -= 8;
        out[size++] = (byte) (value >>> bits);
      }
    }
    return Arrays.copyOf(out, size);
  }
}
