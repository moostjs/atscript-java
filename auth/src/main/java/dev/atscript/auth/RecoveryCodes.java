package dev.atscript.auth;

import dev.atscript.AtModel;
import dev.atscript.auth.UserException.Type;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Recovery codes: one-time codes for users who have lost their second factor. Each stands in for it, after
 * the password. They are no factor themselves: they go with the last one.
 *
 * <p>The table keeps hashes, in the field {@code recoveryCodes}, as {@code @aooth/user} does.
 */
public final class RecoveryCodes<T extends AtModel> {
  /** How many codes a list has. */
  public static final int COUNT = 10;

  /** (no I, L, O and U: they are read as something else) */
  private static final String ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";

  /** So many other writes to the same user may be faster: what someone has shown must not be lost to them. */
  private static final int RETRIES = 10;

  private static final SecureRandom RANDOM = new SecureRandom();

  private final Users<T> users;

  private RecoveryCodes(Users<T> users) {
    this.users = users;
  }

  /** @throws IllegalArgumentException when the model of the users has no field for them */
  public static <T extends AtModel> RecoveryCodes<T> of(Users<T> users) {
    if (!users.keepsRecoveryCodes()) {
      throw new IllegalArgumentException(
          "The model of the users has no field recoveryCodes: raise @aooth/user to ^0.2.87, and sync the table");
    }
    return new RecoveryCodes<>(users);
  }

  /** A new list, as {@code 7K2M-QX4T-9B0R-HZ5E}. None is good before {@link #save}. */
  public static List<String> generate() {
    return Stream.generate(RecoveryCodes::code).limit(COUNT).toList();
  }

  private static String code() {
    byte[] random = new byte[16];
    RANDOM.nextBytes(random);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < random.length; i++) {
      if (i > 0 && i % 4 == 0) {
        out.append('-');
      }
      out.append(ALPHABET.charAt(random[i] & 31));
    }
    return out.toString();
  }

  /**
   * A new list for a user, in place of the one they have. Show it once: it cannot be read again.
   *
   * <p>Only for someone who has just set up a second factor or shown one.
   *
   * @throws UserException {@code MFA_NOT_CONFIGURED} when the user has no second factor
   */
  public List<String> create(String id) {
    List<String> codes = generate();
    save(id, codes, user -> {});
    return codes;
  }

  /**
   * Has a list of {@link #generate} be the one of a user, once they have seen it.
   *
   * @param check is given the user as they are at that moment, and throws to refuse it
   * @throws UserException {@code MFA_NOT_CONFIGURED} when the user has no second factor
   */
  public void save(String id, List<String> codes, Consumer<User<T>> check) {
    users.change(
        id,
        RETRIES,
        user -> {
          check.accept(user);
          if (!user.hasFactor()) {
            throw new UserException(Type.MFA_NOT_CONFIGURED);
          }
          return Values.of("recoveryCodes", hashes(id, codes));
        });
  }

  /**
   * {@link #save} for someone invited, on behalf of their link.
   *
   * @return false when the link is no longer good: then nothing is changed
   */
  public boolean saveInvited(String id, String nonce, List<String> codes, Consumer<User<T>> check) {
    return users.updateInvited(
        id,
        nonce,
        user -> {
          check.accept(user);
          return Values.of("recoveryCodes", hashes(id, codes));
        });
  }

  private static List<String> hashes(String id, List<String> codes) {
    return codes.stream().map(code -> hash(id, code)).toList();
  }

  /**
   * Checks a code in place of the second factor, after the password. It is used up. Capitals, spaces and
   * dashes do not matter. Tell the user of it: it may not have been them.
   *
   * <p>Wrong ones count together with wrong passwords. Not to be called in a transaction, which would
   * forget them.
   *
   * @return how many are left
   * @throws UserException {@code MFA_INVALID}, {@code MFA_NOT_CONFIGURED} when the user has no codes, or as
   *     {@link Users#checkCanSignIn}
   */
  public int check(String id, String code) {
    return users.useRecoveryCode(id, hash(id, code));
  }

  /** How many codes a user has left. */
  public int left(String id) {
    return users.get(id).recoveryCodes();
  }

  /**
   * Tells the codes of a user, and the second factors they stand in for, from those at another time: a list
   * that was shown is for one state of them only.
   */
  public static String state(User<?> user) {
    List<Object> out = new ArrayList<>(user.recoveryCodeHashes());
    user.factors().stream()
        .filter(SecondFactor::confirmed)
        .forEach(one -> out.add(List.of(one.name(), one.value() == null ? "" : one.value())));
    user.passkeys().forEach(one -> out.add(List.of(Passkeys.FACTOR, one.id())));
    return sha256(out.toString());
  }

  /** (80 random bits cannot be tried out: a slow hash would add nothing) */
  static String hash(String id, String code) {
    String plain =
        (code == null ? "" : code)
            .toUpperCase(Locale.ROOT)
            .replaceAll("[^0-9A-Z]", "")
            .replace('O', '0')
            .replace('I', '1')
            .replace('L', '1');
    return sha256(id + ":" + plain);
  }

  private static String sha256(String text) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  /**
   * Adds to a patch that there are no codes any more, when the user has no second factor before it or after
   * it: none may be waiting for a new first one, either.
   */
  static Map<String, Object> dropped(
      User<?> user, Map<String, Object> patch, List<Map<String, Object>> factors, List<?> passkeys) {
    boolean after = !passkeys.isEmpty() || factors.stream().anyMatch(one -> Values.is(one.get("confirmed")));
    return user.recoveryCodes() == 0 || user.hasFactor() && after
        ? patch
        : Values.with(patch, "recoveryCodes", List.of());
  }
}
