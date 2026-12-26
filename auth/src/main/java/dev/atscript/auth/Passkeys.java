package dev.atscript.auth;

import dev.atscript.AtModel;
import dev.atscript.auth.PasskeyChallenge.Purpose;
import dev.atscript.auth.UserException.Type;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * Passkeys: signing in with the fingerprint, the face or the PIN of a device, or with a security key.
 *
 * <p>Each time, {@code options} go to the browser and the {@link PasskeyChallenge} stays here. What the
 * browser returns, {@code credential.toJSON()}, comes back with that challenge, as JSON text or as a map.
 *
 * @param <T> the model of the app, which extends {@code AoothUserCredentials}
 */
public final class Passkeys<T extends AtModel> {
  /** The factor {@link Users#setDefaultFactor} takes for the passkeys of a user. */
  public static final String FACTOR = "passkey";

  /** The most a user can have. */
  public static final int MOST = 20;

  private static final int NAME_LENGTH = 100;
  private static final int RETRIES = 10;

  /** (a form to sign in may wait) */
  private static final Duration FORM_TIME = Duration.ofHours(1);

  private static final Duration STEP_TIME = Duration.ofMinutes(10);

  /** (the clocks of several servers) */
  private static final Duration USED_GRACE = Duration.ofMinutes(1);

  private static final System.Logger LOG = System.getLogger(Passkeys.class.getName());

  /**
   * Remembers the challenges that were used, so that each is good once. All servers of an app have to share
   * it.
   */
  @FunctionalInterface
  public interface Uses {
    /**
     * Counts one more, and keeps the number for this time.
     *
     * @return how many there are now. Of several at once no two get the same number
     */
    long hit(String key, Duration time);
  }

  private final Users<T> users;
  private final PasskeySite site;
  private final Uses uses;

  private Passkeys(Users<T> users, PasskeySite site, Uses uses) {
    this.users = users;
    this.site = site;
    this.uses = uses;
  }

  public static <T extends AtModel> Passkeys<T> of(Users<T> users, PasskeySite site, Uses uses) {
    return new Passkeys<>(users, site, uses);
  }

  // ── Add ───────────────────────────────────────────────────────────────────

  /**
   * Asks the browser for a new passkey, with {@code navigator.credentials.create()}. Good for 10 minutes.
   *
   * <p>Only for a user who has just shown who they are: a passkey stays when the password is changed. The
   * browser keeps the id of the user with it, which must not be personal, as an e-mail address is.
   *
   * @throws UserException {@code PASSKEY_LIMIT_REACHED}
   */
  public PasskeyRequest addOptions(String id) {
    User<T> user = users.get(id);
    if (user.passkeyMaps().size() >= MOST) {
      throw new UserException(Type.PASSKEY_LIMIT_REACHED);
    }
    byte[] handle = user.id().getBytes(StandardCharsets.UTF_8);
    if (handle.length > 64) {
      throw new IllegalStateException("Passkeys need ids of users of at most 64 bytes");
    }
    PasskeyChallenge challenge = challenge(Purpose.ADD, id, openInvite(user), STEP_TIME);
    return new PasskeyRequest(
        Values.of(
            "rp", Values.of("id", site.rpId(), "name", site.rpName()),
            "user",
                Values.of(
                    "id", PasskeyCheck.text(handle), "name", user.username(), "displayName", user.username()),
            "challenge", challenge.value(),
            "pubKeyCredParams",
                PasskeyCheck.ALGORITHMS.stream().map(alg -> Values.of("type", "public-key", "alg", alg)).toList(),
            "timeout", STEP_TIME.toMillis(),
            "excludeCredentials", descriptors(user),
            "authenticatorSelection",
                Values.of(
                    "residentKey", "required", "requireResidentKey", true, "userVerification", "required"),
            "attestation", "none"),
        challenge);
  }

  /**
   * Adds the passkey the browser has made.
   *
   * <p>The first factor of a user ends the trust in their devices: those did not show one. Whether the user
   * may sign in is not asked, so that someone invited can add one too; the link they came by has to be good
   * still.
   *
   * @param response what the browser returned
   * @param challenge that of {@link #addOptions}, or null when it was lost
   * @param name what the user calls it: cut after 100 characters, and {@code Passkey} when it is empty
   * @throws UserException {@code PASSKEY_INVALID}, {@code PASSKEY_EXPIRED} when it is late or used, {@code
   *     PASSKEY_ALREADY_ADDED} or {@code PASSKEY_LIMIT_REACHED}
   */
  public Passkey add(String id, Object response, PasskeyChallenge challenge, String name) {
    open(challenge, Purpose.ADD);
    if (!id.equals(challenge.userId())) {
      throw PasskeyCheck.refused("challenge");
    }
    Map<String, Object> added = PasskeyCheck.added(response, challenge.value(), site);
    use(challenge);
    added.put("name", name(name));
    added.put("createdAt", users.clock().millis());
    users.change(
        id,
        RETRIES,
        user -> {
          if (!Objects.equals(challenge.inviteNonce(), openInvite(user))) {
            throw PasskeyCheck.refused("challenge");
          }
          List<Map<String, Object>> there = user.passkeyMaps();
          if (find(there, (String) added.get("id")) != null) {
            throw new UserException(Type.PASSKEY_ALREADY_ADDED);
          }
          if (there.size() >= MOST) {
            throw new UserException(Type.PASSKEY_LIMIT_REACHED);
          }
          Map<String, Object> patch =
              Values.of("passkeys", Stream.concat(there.stream(), Stream.of(added)).toList());
          if (!user.hasFactor()) {
            Users.untrusted(user, patch);
          }
          return RecoveryCodes.dropped(user, patch, user.factorMaps(), List.of(added));
        });
    return Passkey.of(added);
  }

  // ── Sign in ───────────────────────────────────────────────────────────────

  /**
   * Asks the browser for a passkey to sign in with, by {@code navigator.credentials.get()}: it offers those
   * it has for this site, and the answer says who it is. Good for an hour, as a form may wait.
   */
  public PasskeyRequest signInOptions() {
    return options(null, List.of(), FORM_TIME);
  }

  /**
   * Asks for a passkey of one user: as a second factor, or before something important. Good for 10 minutes.
   *
   * <p>Only once the user has shown something: the passkeys are in the options, and tell a stranger that
   * there is such an account.
   *
   * @throws UserException {@code PASSKEY_NOT_FOUND} when they have none
   */
  public PasskeyRequest proofOptions(String id) {
    List<Map<String, Object>> passkeys = descriptors(users.get(id));
    // (an empty list means any passkey, for the browser)
    if (passkeys.isEmpty()) {
      throw new UserException(Type.PASSKEY_NOT_FOUND);
    }
    return options(id, passkeys, STEP_TIME);
  }

  private PasskeyRequest options(String id, List<Map<String, Object>> passkeys, Duration time) {
    PasskeyChallenge challenge = challenge(Purpose.LOGIN, id, null, time);
    return new PasskeyRequest(
        Values.of(
            "challenge", challenge.value(),
            "timeout", time.toMillis(),
            "rpId", site.rpId(),
            "allowCredentials", passkeys,
            "userVerification", "required"),
        challenge);
  }

  /**
   * Signs in with a passkey, and notes that as {@link Users#recordLogin} does.
   *
   * <p>A refused one does not count towards the lock of an account: nobody can guess one, and strangers
   * could lock an account.
   *
   * @param response what the browser returned
   * @param challenge that of the options, or null when it was lost
   * @throws UserException {@code PASSKEY_EXPIRED} when it is late or used; {@code PASSKEY_INVALID} for all
   *     else that is wrong with the answer, also when there is no such user: the {@code reason} in the
   *     details is for the log and not for the browser. {@code INACTIVE} or {@code LOCKED} are told to the
   *     right passkey only
   */
  public PasskeySignIn<T> signIn(Object response, PasskeyChallenge challenge) {
    return check(response, challenge, true);
  }

  /**
   * As {@link #signIn}, and does not note a sign-in: for a second factor, and before something important.
   * With the challenge of {@link #proofOptions} the passkey is one of that user.
   */
  public PasskeySignIn<T> check(Object response, PasskeyChallenge challenge) {
    return check(response, challenge, false);
  }

  private PasskeySignIn<T> check(Object response, PasskeyChallenge challenge, boolean record) {
    open(challenge, Purpose.LOGIN);
    PasskeyCheck.Answer answer = PasskeyCheck.answer(response, challenge.value(), site);
    String id = answer.userId() == null ? challenge.userId() : answer.userId();
    if (id == null) {
      throw PasskeyCheck.refused("unknown");
    }
    if (challenge.userId() != null && !challenge.userId().equals(id)) {
      throw PasskeyCheck.refused("challenge");
    }
    Map<String, Object> passkey =
        users
            .find(id)
            // (a database may compare texts loosely)
            .filter(user -> user.id().equals(id))
            .map(user -> find(user.passkeyMaps(), answer.id()))
            .orElseThrow(() -> PasskeyCheck.refused("unknown"));
    PasskeyCheck.signature(passkey, answer);
    use(challenge);

    // (all else is decided on the row as it is written)
    List<PasskeySignIn<T>> out = new ArrayList<>();
    users.change(
        id,
        RETRIES,
        user -> {
          out.clear();
          Map<String, Object> account = users.usable(user);
          Map<String, Object> now = find(user.passkeyMaps(), answer.id());
          if (now == null || !passkey.get("publicKey").equals(now.get("publicKey"))) {
            throw PasskeyCheck.refused("unknown");
          }
          long time = users.clock().millis();
          Map<String, Object> used = Values.with(now, "signCount", answer.counter());
          used.put("backedUp", answer.synced());
          used.put("lastUsedAt", time);
          if (record) {
            account.put("lastLogin", time);
            account.put("failedLoginAttempts", 0);
          }
          long before = Values.number(now.get("signCount"));
          out.add(
              new PasskeySignIn<>(
                  user,
                  user.lastLogin() == 0,
                  Passkey.of(used),
                  (answer.counter() > 0 || before > 0) && answer.counter() <= before));
          Map<String, Object> patch =
              Values.of("passkeys", user.passkeyMaps().stream().map(one -> one == now ? used : one).toList());
          if (!account.isEmpty()) {
            patch.put("account", account);
          }
          return patch;
        });
    PasskeySignIn<T> done = out.get(0);
    if (done.counterWentBack()) {
      LOG.log(
          System.Logger.Level.WARNING,
          "The counter of a passkey of user {0} did not go up: it may have been copied",
          id);
    }
    return done;
  }

  // ── The passkeys of a user ────────────────────────────────────────────────

  /** The passkeys of a user, the oldest first. */
  public List<Passkey> of(String id) {
    return users.get(id).passkeys();
  }

  /**
   * @param name as in {@link #add}
   * @throws UserException {@code PASSKEY_NOT_FOUND}
   */
  public void rename(String id, String passkeyId, String name) {
    users.change(
        id,
        RETRIES,
        user -> {
          if (find(user.passkeyMaps(), passkeyId) == null) {
            throw new UserException(Type.PASSKEY_NOT_FOUND);
          }
          return Values.of(
              "passkeys",
              user.passkeyMaps().stream()
                  .map(one -> passkeyId.equals(one.get("id")) ? Values.with(one, "name", name(name)) : one)
                  .toList());
        });
  }

  /**
   * Removes a passkey. Sessions go on: end them with {@link Sessions#revokeAll} when a device was lost.
   *
   * @return false when the user does not have it
   * @throws UserException {@code LAST_SIGN_IN_METHOD} when it is the last one of a user who has not set a
   *     password: nobody could sign in any more
   */
  public boolean remove(String id, String passkeyId) {
    return remove(id, passkeyId, false, user -> true);
  }

  /**
   * @param otherSignIn whether the user can sign in in another way, as with an account elsewhere
   * @param may whether the user, as they are at that moment, may be without it
   * @return whether it was removed
   */
  public boolean remove(String id, String passkeyId, boolean otherSignIn, Predicate<User<T>> may) {
    return users.change(
        id,
        RETRIES,
        user -> {
          if (find(user.passkeyMaps(), passkeyId) == null || !may.test(user)) {
            return null;
          }
          List<Map<String, Object>> rest =
              user.passkeyMaps().stream().filter(one -> !passkeyId.equals(one.get("id"))).toList();
          if (rest.isEmpty() && user.initialPassword() && !otherSignIn) {
            throw new UserException(Type.LAST_SIGN_IN_METHOD);
          }
          Map<String, Object> patch = Values.of("passkeys", rest);
          if (rest.isEmpty() && FACTOR.equals(user.defaultFactor())) {
            patch.put("mfa", Map.of("defaultMethod", ""));
          }
          return RecoveryCodes.dropped(user, patch, user.factorMaps(), rest);
        });
  }

  private static Map<String, Object> find(List<Map<String, Object>> passkeys, String id) {
    return passkeys.stream().filter(one -> id.equals(one.get("id"))).findFirst().orElse(null);
  }

  /** The passkeys of a user, named for the browser. */
  private static List<Map<String, Object>> descriptors(User<?> user) {
    return user.passkeyMaps().stream()
        .map(
            one -> {
              Map<String, Object> out = Values.of("type", "public-key", "id", one.get("id"));
              if (one.get("transports") != null) {
                out.put("transports", one.get("transports"));
              }
              return out;
            })
        .toList();
  }

  // ── Challenges ────────────────────────────────────────────────────────────

  private PasskeyChallenge challenge(Purpose purpose, String id, String inviteNonce, Duration time) {
    return new PasskeyChallenge(
        Hmac.token(), purpose, id, inviteNonce, users.clock().millis() + time.toMillis());
  }

  private void open(PasskeyChallenge challenge, Purpose purpose) {
    if (challenge == null || users.clock().millis() >= challenge.expiresAt()) {
      throw new UserException(Type.PASSKEY_EXPIRED);
    }
    if (challenge.purpose() != purpose) {
      throw PasskeyCheck.refused("challenge");
    }
  }

  /** After a right answer: of any number of requests with this challenge, one passes. */
  private void use(PasskeyChallenge challenge) {
    String key = PasskeyCheck.text(PasskeyCheck.sha256(PasswordHashes.utf8(challenge.value())));
    Duration time = Duration.ofMillis(challenge.expiresAt() - users.clock().millis()).plus(USED_GRACE);
    if (uses.hit("passkey:" + key, time) != 1) {
      throw new UserException(Type.PASSKEY_EXPIRED);
    }
  }

  /** The mark of the link of someone invited, empty when there is none, or null for others. */
  private static String openInvite(User<?> user) {
    return !user.invited() ? null : user.inviteNonce() == null ? "" : user.inviteNonce();
  }

  /** What was typed without what cannot be seen, cut, and never empty. */
  static String name(String typed) {
    StringBuilder out = new StringBuilder();
    trim(typed == null ? "" : typed)
        .codePoints()
        .limit(NAME_LENGTH)
        .filter(one -> Character.getType(one) != Character.CONTROL && Character.getType(one) != Character.SURROGATE)
        .forEach(out::appendCodePoint);
    String name = trim(out.toString());
    return name.isEmpty() ? "Passkey" : name;
  }

  /** (as JavaScript does it) */
  private static String trim(String text) {
    int from = 0;
    int to = text.length();
    while (from < to && isSpace(text.charAt(from))) {
      from++;
    }
    while (from < to && isSpace(text.charAt(to - 1))) {
      to--;
    }
    return text.substring(from, to);
  }

  private static boolean isSpace(char c) {
    return Character.isSpaceChar(c) || c >= '\t' && c <= '\r' || c == '\uFEFF';
  }
}
