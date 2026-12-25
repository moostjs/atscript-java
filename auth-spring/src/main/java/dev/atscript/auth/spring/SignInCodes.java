package dev.atscript.auth.spring;

import dev.atscript.db.RequestException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The codes sent to users. A state has a digest of its code with a key of the server, so that who reads the
 * states cannot find the code by trying them all. How often one is tried is counted elsewhere: a state can
 * be sent again.
 */
final class SignInCodes {
  /** What is wrong with a code. */
  enum Wrong {
    EXPIRED("AOOTH_CODE_EXPIRED"),
    TOO_MANY("AOOTH_TOO_MANY_CODE_ATTEMPTS"),
    INVALID("AOOTH_INVALID_CODE");

    final String message;

    Wrong(String message) {
      this.message = message;
    }
  }

  /** In place of a code: it is never right. */
  static final String NONE = "\0";

  private static final SecureRandom RANDOM = new SecureRandom();
  private static final Duration GRACE = Duration.ofMinutes(1);

  private final AuthProperties.Codes set;
  private final Counters counters;
  private final Clock clock;
  private final SecretKeySpec key;

  SignInCodes(AuthProperties.Codes set, Counters counters, Clock clock, String secret) {
    this.set = set;
    this.counters = counters;
    this.clock = clock;
    this.key =
        new SecretKeySpec(
            digest(new SecretKeySpec(utf8(secret), "HmacSHA256"), "atscript sign-in codes"), "HmacSHA256");
  }

  private static byte[] utf8(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private static byte[] digest(SecretKeySpec key, String text) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(key);
      return mac.doFinal(utf8(text));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String text(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  static String sha256(String text) {
    try {
      return text(MessageDigest.getInstance("SHA-256").digest(utf8(text)));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** What codes are for: an address of a user. */
  static String target(String purpose, String userId, String address) {
    return sha256(
        String.join("|", purpose, userId == null ? "" : userId, address == null ? "" : address.strip())
            .toLowerCase(Locale.ROOT));
  }

  private static RequestException limitReached() {
    return RequestException.refused(
        429,
        "Too Many Requests",
        "Too many code attempts. Try again later.",
        "AOOTH_CODE_LIMIT_REACHED",
        Map.of());
  }

  private String mine(String key, String ip) {
    return key + ":" + client(ip);
  }

  /** Who asks, for what is counted. */
  static String client(String ip) {
    return sha256(network(ip));
  }

  /** The /64 of an IPv6 address: one connection has all addresses in it. */
  static String network(String ip) {
    if (ip.indexOf(':') < 0) {
      return ip;
    }
    try {
      // (no name has a colon: nothing is looked up)
      byte[] address = InetAddress.getByName(ip.split("%", 2)[0]).getAddress();
      return address.length == 4
          ? InetAddress.getByAddress(address).getHostAddress()
          : HexFormat.of().formatHex(address, 0, 8);
    } catch (UnknownHostException e) {
      return ip;
    }
  }

  private void refuseTooMany(String target, String ip) {
    String wrong = "code-wrong:" + target;
    if (counters.count(mine(wrong, ip)) >= set.wrong() || counters.count(wrong) >= set.wrongOverall()) {
      throw limitReached();
    }
  }

  /**
   * Whether a code may be sent now: not when one was just sent.
   *
   * @param userId whose messages are counted, or null
   */
  boolean maySend(String target, String userId, String ip) {
    if (userId != null
        && counters.hit("code-user:" + userId, Duration.ofHours(1)) > set.sentToUser()) {
      throw limitReached();
    }
    refuseTooMany(target, ip);
    String sent = "code-sent:" + target;
    return counters.hit(mine(sent, ip), set.resendAfter()) == 1 && within(sent, ip, set.sent());
  }

  /**
   * Whether there may be one more of what is counted within the window. When others have used it all up, who
   * has not asked yet gets one all the same, up to three times as many: or it would be easy to keep a user
   * from their messages.
   */
  boolean within(String key, String ip, int most) {
    long before = counters.count(key);
    boolean first = counters.hit(mine("first:" + key, ip), set.window()) == 1;
    if (before >= (first ? 3L * most : most)) {
      return false;
    }
    counters.hit(key, set.window());
    return true;
  }

  /** Whether {@link #maySend} would say no, without counting. */
  boolean mustWait(String target, String ip) {
    String sent = "code-sent:" + target;
    return counters.count(mine(sent, ip)) > 0 || counters.count(sent) >= set.sent();
  }

  /**
   * Makes a code. The one before is good no more.
   *
   * @param sent whether it is sent: nothing is right in place of one that is not
   */
  String make(SignInState state, String binding, boolean sent) {
    StringBuilder code = new StringBuilder();
    for (int i = 0; i < set.length(); i++) {
      code.append((char) ('0' + RANDOM.nextInt(10)));
    }
    byte[] nonce = new byte[16];
    RANDOM.nextBytes(nonce);
    state.codeNonce = text(nonce);
    state.codeDigest = digest(state.codeNonce, binding, sent ? code.toString() : NONE);
    state.codeUntil = clock.millis() + set.time().toMillis();
    return code.toString();
  }

  private String digest(String nonce, String binding, String code) {
    return text(digest(key, nonce + "|" + binding + "|" + code));
  }

  /** Null for the right code, which is used up then. */
  Wrong check(SignInState state, String code, String binding, String target, String ip) {
    refuseTooMany(target, ip);
    long now = clock.millis();
    if (state.codeNonce == null || now > state.codeUntil) {
      return Wrong.EXPIRED;
    }
    Duration time = Duration.ofMillis(state.codeUntil - now).plus(GRACE);
    long attempts = counters.hit("code-tried:" + state.codeNonce, time);
    if (attempts > set.attempts()) {
      return Wrong.TOO_MANY;
    }
    if (code.equals(NONE)
        || !MessageDigest.isEqual(
            utf8(digest(state.codeNonce, binding, code)), utf8(state.codeDigest))) {
      String wrong = "code-wrong:" + target;
      boolean spent =
          counters.hit(mine(wrong, ip), set.window()) > set.wrong()
              | counters.hit(wrong, set.window()) > set.wrongOverall();
      return spent || attempts >= set.attempts() ? Wrong.TOO_MANY : Wrong.INVALID;
    }
    long used = counters.hit("code-used:" + state.codeNonce, time);
    state.clearCode();
    if (used > 1) {
      return Wrong.EXPIRED;
    }
    // (who has the code need not wait for the next one)
    counters.reset(mine("code-sent:" + target, ip));
    return null;
  }

  /** Notes for the form that a code was sent, or that it has to wait. */
  void sent(SignInState state, boolean may, String masked) {
    state.notSent = !may;
    state.sentTo = may ? masked : null;
    state.codeLength = set.length();
    state.resendAt = clock.millis() + set.resendAfter().toMillis();
  }

  /** How many seconds the user has to wait until another code can be sent. */
  long seconds(long until) {
    long now = clock.millis();
    return ((until > now ? until - now : set.resendAfter().toMillis()) + 999) / 1000;
  }
}
