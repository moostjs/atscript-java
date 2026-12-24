package dev.atscript.auth;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.Semaphore;
import org.bouncycastle.crypto.generators.SCrypt;

/**
 * Makes and checks password hashes with scrypt, as {@code $scrypt$N=16384,r=8,p=5,l=64$salt$hash}.
 * {@code @aooth/user} has the same ones, so both can share a table of users.
 *
 * <p>Each hash takes 16 MB and some 50 ms of one processor. No more are computed at the same time than
 * there are processors, the others wait: many sign-ins at once cannot use up the memory.
 */
public final class PasswordHashes {
  private static final String PREFIX = "$scrypt$";
  private static final int SALT = 32;
  private static final int LENGTH = 64;

  /** What a stored hash may ask for: 512 MB. */
  private static final long MEMORY = 512L << 20;

  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
  private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
  private static final Semaphore RUNNING =
      new Semaphore(Runtime.getRuntime().availableProcessors(), true);

  /** The work of a hash, as OWASP recommends it. */
  public static final PasswordHashes DEFAULT = new PasswordHashes("", 16384, 8, 5);

  private record Parts(int n, int r, int p, byte[] salt, byte[] hash) {
    long work() {
      return (long) n * r * p;
    }
  }

  private final SecureRandom random = new SecureRandom();
  private final String pepper;
  private final int n;
  private final int r;
  private final int p;

  private PasswordHashes(String pepper, int n, int r, int p) {
    if (!affordable(n, r, p)) {
      throw new IllegalArgumentException(
          "No work for scrypt: n must be a power of 2 above 1, r and p positive, and n * r * 128 at most 512 MB");
    }
    this.pepper = pepper;
    this.n = n;
    this.r = r;
    this.p = p;
  }

  /**
   * These with a secret in front of each password. A stolen table is of no use without it. It is kept
   * outside of the database, and can never be changed: no password would be right any more.
   */
  public PasswordHashes withPepper(String pepper) {
    return new PasswordHashes(pepper, n, r, p);
  }

  /**
   * These with other work for new hashes. Those there are stay good; a weaker one is replaced when its
   * user signs in.
   *
   * @param n memory and time: a power of 2
   * @param r the size of a block, usually 8
   * @param p how many times it is done
   */
  public PasswordHashes withWork(int n, int r, int p) {
    return new PasswordHashes(pepper, n, r, p);
  }

  private static boolean affordable(long n, long r, long p) {
    return n > 1
        && n <= 1 << 24
        && Long.bitCount(n) == 1
        && r > 0
        && r <= 1024
        && p > 0
        && p <= 1024
        && 128 * n * r <= MEMORY;
  }

  /** A new hash of a password: another one each time. */
  public String hash(String password) {
    byte[] salt = new byte[SALT];
    random.nextBytes(salt);
    byte[] hash = compute(password, salt, n, r, p, LENGTH);
    return PREFIX + "N=" + n + ",r=" + r + ",p=" + p + ",l=" + LENGTH + "$"
        + ENCODER.encodeToString(salt) + "$" + ENCODER.encodeToString(hash);
  }

  /** Whether a hash is that of the password. One that cannot be read is of none. */
  public boolean matches(String password, String hash) {
    Parts parts = parts(hash);
    return parts != null
        && MessageDigest.isEqual(
            compute(password, parts.salt, parts.n, parts.r, parts.p, parts.hash.length), parts.hash);
  }

  /** Whether a hash was made with less work than new ones are. */
  boolean weaker(String hash) {
    Parts parts = parts(hash);
    return parts != null && parts.work() < work();
  }

  private long work() {
    return (long) n * r * p;
  }

  /**
   * Does the work the check of a weaker hash saved, so that the answer to a wrong password takes as long
   * as for others.
   */
  void evenOut(String password, String hash) {
    Parts parts = parts(hash);
    if (parts == null) {
      hash(password);
      return;
    }
    long more = Math.round((double) work() / ((long) parts.n * parts.r)) - parts.p;
    // (in steps: a very weak hash would need more than scrypt does at once)
    for (; more > 0; more -= 1024) {
      compute(password, parts.salt, parts.n, parts.r, (int) Math.min(more, 1024), LENGTH);
    }
  }

  private byte[] compute(String password, byte[] salt, int n, int r, int p, int length) {
    byte[] secret = utf8(pepper + password);
    RUNNING.acquireUninterruptibly();
    try {
      return SCrypt.generate(secret, salt, n, r, p, length);
    } finally {
      RUNNING.release();
    }
  }

  /** As Node writes it: a half of a surrogate pair becomes U+FFFD, not a question mark. */
  static byte[] utf8(String text) {
    try {
      ByteBuffer out =
          StandardCharsets.UTF_8
              .newEncoder()
              .onMalformedInput(CodingErrorAction.REPLACE)
              .replaceWith(new byte[] {(byte) 0xEF, (byte) 0xBF, (byte) 0xBD})
              .encode(CharBuffer.wrap(text));
      byte[] bytes = new byte[out.remaining()];
      out.get(bytes);
      return bytes;
    } catch (CharacterCodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Parts parts(String hash) {
    if (!hash.startsWith(PREFIX)) {
      return null;
    }
    String[] parts = hash.substring(PREFIX.length()).split("\\$", -1);
    if (parts.length != 3) {
      return null;
    }
    try {
      int[] numbers = new int[4];
      for (String one : parts[0].split(",")) {
        int at = "N=r=p=l=".indexOf(one.substring(0, 2));
        if (at >= 0 && one.charAt(1) == '=') {
          numbers[at / 2] = Integer.parseInt(one.substring(2));
        }
      }
      byte[] value = DECODER.decode(parts[2]);
      return affordable(numbers[0], numbers[1], numbers[2]) && value.length > 0 && value.length == numbers[3]
          ? new Parts(numbers[0], numbers[1], numbers[2], DECODER.decode(parts[1]), value)
          : null;
    } catch (IllegalArgumentException | StringIndexOutOfBoundsException e) {
      return null;
    }
  }

  /** A random password with a letter of both cases, a digit and a special character. */
  public String random(int length) {
    String[] kinds = {
      "abcdefghijklmnopqrstuvwxyz", "ABCDEFGHIJKLMNOPQRSTUVWXYZ", "0123456789", "!@#$%^&*()-_=+"
    };
    String all = String.join("", kinds);
    char[] out = new char[Math.max(length, 8)];
    for (int i = 0; i < out.length; i++) {
      String from = i < kinds.length ? kinds[i] : all;
      out[i] = from.charAt(random.nextInt(from.length()));
    }
    for (int i = out.length - 1; i > 0; i--) {
      int j = random.nextInt(i + 1);
      char one = out[i];
      out[i] = out[j];
      out[j] = one;
    }
    return new String(out);
  }
}
