package dev.atscript.auth;

import dev.atscript.AtDef;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.auth.UserException.Type;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * The users of an app: their passwords, second factors, devices, invitations and locks. They are in a
 * table whose model extends the one of {@code @aooth/user}:
 *
 * <pre>{@code
 * import { AoothUserCredentials } from '@aooth/user/atscript-db/model'
 *
 * @db.table 'users'
 * export interface AppUser extends AoothUserCredentials {
 *     @db.index.unique 'email_idx'
 *     @aooth.user.email
 *     email?: string
 * }
 * }</pre>
 *
 * <pre>{@code
 * Users<AppUser> users = Users.of(AppUser.TYPE, database).rules(PasswordRule.minLength(12)).build();
 *
 * SignIn<AppUser> signIn = users.login("ann@example.com", password);
 * }</pre>
 *
 * <p>Everything but signing in goes by the {@link User#id}, which never changes.
 *
 * <p>{@link #login}, {@link #check}, {@link #reauthenticate}, {@link #changePassword} and {@link
 * #verifyTotp} count each attempt before they look at it. They refuse to run in a transaction: one that
 * is rolled back would forget the count, and passwords could be tried without end.
 *
 * <p>May be shared between threads.
 */
public final class Users<T extends AtModel> {
  /** An id no user has. */
  private static final String NOBODY = "00000000-0000-4000-8000-000000000000";

  private static final int RETRIES = 5;

  private static final SecureRandom RANDOM = new SecureRandom();

  /** An attempt that was counted before it was looked at. */
  private record Attempt<T extends AtModel>(
      User<T> user, boolean counted, Lockout lockout, Long lockEnds, boolean lockedByHand) {
    /** (many may be made at the same time, and each has to be counted) */
    int retries() {
      return retries(lockout);
    }

    static int retries(Lockout lockout) {
      return 10 + 2 * Math.min(lockout.attempts(), 100);
    }
  }

  private final Rows<T> rows;
  private final Database database;
  private final PasswordHashes hashes;
  private final List<PasswordRule> rules;
  private final int history;
  private final long maxAge;
  private final Lockout lockout;
  private final byte[] deviceSecret;
  private final Clock clock;
  private final List<String> handles = new ArrayList<>();
  private final String emailField;
  private final boolean keepsRecoveryCodes;

  /** The hash of no password, for those who are not there. */
  private volatile String noHash;

  /** How users are kept. */
  public static final class Builder<T extends AtModel> {
    private final AtType<T> type;
    private final Database database;
    private PasswordHashes hashes = PasswordHashes.DEFAULT;
    private List<PasswordRule> rules = List.of();
    private int history;
    private Duration maxAge = Duration.ZERO;
    private Lockout lockout = Lockout.DEFAULT;
    private String deviceSecret;
    private Clock clock = Clock.systemUTC();

    private Builder(AtType<T> type, Database database) {
      this.type = type;
      this.database = database;
    }

    public Builder<T> hashes(PasswordHashes hashes) {
      this.hashes = hashes;
      return this;
    }

    /** What new passwords must be like. */
    public Builder<T> rules(PasswordRule... rules) {
      this.rules = List.of(rules);
      return this;
    }

    /** How many passwords before the current one cannot be used again. The current one never can. */
    public Builder<T> history(int passwords) {
      this.history = passwords;
      return this;
    }

    /** After what time a password has to be changed. */
    public Builder<T> maxAge(Duration age) {
      this.maxAge = age;
      return this;
    }

    public Builder<T> lockout(Lockout lockout) {
      this.lockout = lockout;
      return this;
    }

    /** What signs the tokens of devices: at least 32 random characters. Needed for those only. */
    public Builder<T> deviceSecret(String secret) {
      if (secret.length() < 32) {
        throw new IllegalArgumentException(
            "The secret for devices needs at least 32 characters: openssl rand -hex 32");
      }
      this.deviceSecret = secret;
      return this;
    }

    public Builder<T> clock(Clock clock) {
      this.clock = clock;
      return this;
    }

    public Users<T> build() {
      return new Users<>(this);
    }
  }

  /** @param type the table of users of the app */
  public static <T extends AtModel> Builder<T> of(AtType<T> type, Database database) {
    return new Builder<>(type, database);
  }

  private Users(Builder<T> set) {
    this.rows = Rows.of(set.type, set.database);
    this.database = set.database;
    this.hashes = set.hashes;
    this.rules = set.rules;
    this.history = set.history;
    this.maxAge = set.maxAge.toMillis();
    this.lockout = set.lockout;
    this.deviceSecret = set.deviceSecret == null ? null : PasswordHashes.utf8(set.deviceSecret);
    this.clock = set.clock;
    AtDef model = set.type.node().type();
    for (String name : List.of("id", "username", "version", "password", "account", "mfa")) {
      if (!model.propNames().contains(name)) {
        throw new IllegalArgumentException(
            set.type.javaType().getSimpleName() + " does not extend AoothUserCredentials: it has no " + name);
      }
    }
    this.keepsRecoveryCodes = model.propNames().contains("recoveryCodes");
    this.emailField = handle(model, "aooth.user.email");
    handle(model, "aooth.user.phone");
  }

  boolean keepsRecoveryCodes() {
    return keepsRecoveryCodes;
  }

  /** The field users can sign in with instead of their name, or null. */
  private String handle(AtDef model, String annotation) {
    List<String> fields =
        model.propNames().stream().filter(name -> model.prop(name).meta(annotation) != null).toList();
    if (fields.size() > 1) {
      throw new IllegalArgumentException("@" + annotation + " is on several fields: " + fields);
    }
    if (fields.isEmpty()) {
      return null;
    }
    AtNode field = model.prop(fields.get(0));
    if (field.meta("db.index.unique") == null) {
      // (or it would be chance whose account it is)
      throw new IllegalArgumentException(
          "@" + annotation + " on " + fields.get(0) + " needs a @db.index.unique: it has to name one user only");
    }
    handles.add(fields.get(0));
    return fields.get(0);
  }

  // ── Find ──────────────────────────────────────────────────────────────────

  public Optional<User<T>> find(String id) {
    return first("id", id);
  }

  /** @throws UserException {@code NOT_FOUND} */
  public User<T> get(String id) {
    return find(id).orElseThrow(() -> new UserException(Type.NOT_FOUND));
  }

  /** The user someone signs in as: by name, else by a field with {@code @aooth.user.email} or {@code .phone}. */
  public Optional<User<T>> findByHandle(String handle) {
    Optional<User<T>> out = first("username", handle);
    for (int i = 0; out.isEmpty() && i < handles.size(); i++) {
      out = first(handles.get(i), handle);
    }
    return out;
  }

  private Optional<User<T>> first(String field, String value) {
    return rows.first(Map.of(field, value)).map(User::new);
  }

  /**
   * The name, address or number of a user that is the typed one, as it is stored, or null.
   *
   * <p>To be asked before something is sent to an address someone typed. That a user was found by it is
   * not enough: a database may take {@code ana@éxample.com} for {@code ana@example.com}.
   */
  public String storedHandle(User<T> user, String typed) {
    String wanted = plain(typed);
    if (wanted.isEmpty()) {
      return null;
    }
    for (Map.Entry<String, Object> field : user.values().entrySet()) {
      if (!field.getKey().equals("id")
          && field.getValue() instanceof String value
          && plain(value).equals(wanted)) {
        return value;
      }
    }
    return null;
  }

  private static String plain(String text) {
    return text.strip().toLowerCase(Locale.ROOT);
  }

  // ── Create and change ─────────────────────────────────────────────────────

  /**
   * Stores a new user, who is not active yet: {@link #activate} lets them sign in. The rules for
   * passwords are not asked, see {@link #checkRules}.
   *
   * @param password null for a random one nobody knows
   * @param fields those of the app
   * @throws UserException {@code ALREADY_EXISTS}
   */
  public User<T> create(String username, String password, Map<String, Object> fields) {
    return create(username, password, fields, Map.of());
  }

  private User<T> create(
      String username, String password, Map<String, Object> fields, Map<String, Object> more) {
    if (username.isBlank() || password != null && password.isEmpty()) {
      throw new IllegalArgumentException("A user needs a name, and a password or null");
    }
    String id = UUID.randomUUID().toString();
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("id", id);
    row.put("username", username);
    row.put(
        "password", newPassword(password == null ? hashes.random(16) : password, List.of(), password == null));
    Map<String, Object> account =
        Values.of(
            "active", false,
            "locked", false,
            "lockReason", "",
            "lockEnds", 0,
            "failedLoginAttempts", 0,
            "lastLogin", 0);
    account.putAll(more);
    row.put("account", account);
    row.put("mfa", noFactors());
    row.putAll(fields);
    try {
      rows.insert(row);
    } catch (RequestException e) {
      throw taken(e, "User \"" + username + "\" already exists");
    }
    return get((String) row.get("id"));
  }

  /**
   * Stores someone who signs up with an address they have shown to be theirs: they have no password yet, and
   * {@link #activate} lets them sign in. Who did not come to the end the last time goes on with the same user.
   *
   * <p>The address goes to the field with {@code @aooth.user.email}, if there is one and the app does not
   * give it itself; null there leaves it empty.
   *
   * @param fields those of the app
   * @throws UserException {@code ALREADY_EXISTS}
   */
  public User<T> signUp(String email, Map<String, Object> fields) {
    return signUp(email, null, () -> fields);
  }

  /**
   * The same for someone who has chosen a name to sign in with. Who goes on with the same user has the name
   * they have chosen now.
   *
   * @param username the address itself for someone who wants no other name
   * @param fields those of the app; only asked for when there will be a user
   * @throws UserException {@code ALREADY_EXISTS}, or {@code USERNAME_TAKEN} when only the name is in the way
   */
  public User<T> signUp(String email, String username, Supplier<Map<String, Object>> fields) {
    User<T> before = findByHandle(email).orElse(null);
    if (!maySignUp(before, email)) {
      throw new UserException(Type.ALREADY_EXISTS);
    }
    String name = email.equals(username) ? null : username;
    if (isTaken(name, before)) {
      throw new UserException(Type.USERNAME_TAKEN);
    }
    Map<String, Object> row = withAddress(fields.get(), email);
    try {
      if (before == null) {
        return create(name == null ? email : name, null, row, Map.of("pendingSignup", true));
      }
      if (username != null) {
        row.putIfAbsent("username", username);
      }
      return row.isEmpty() ? before : update(before.id(), row);
    } catch (UserException e) {
      // (someone else may have been faster)
      throw e.type() == Type.ALREADY_EXISTS && isTaken(name, before)
          ? new UserException(Type.USERNAME_TAKEN)
          : e;
    }
  }

  /** Whether {@link #signUp} takes someone with this address: nobody has it, or who has did not finish. */
  public boolean maySignUp(String email) {
    return maySignUp(findByHandle(email).orElse(null), email);
  }

  private Map<String, Object> withAddress(Map<String, Object> fields, String email) {
    Map<String, Object> out = new LinkedHashMap<>(fields);
    if (emailField != null && !out.containsKey(emailField) && email.contains("@")) {
      out.put(emailField, email);
    }
    return out;
  }

  private boolean maySignUp(User<T> before, String email) {
    return before == null
        || before.unfinishedSignup() && storedHandle(before, email) != null;
  }

  private boolean isTaken(String name, User<T> by) {
    return name != null
        && findByHandle(name).filter(one -> by == null || !one.id().equals(by.id())).isPresent();
  }

  private static Map<String, Object> noFactors() {
    return Values.of("methods", List.of(), "defaultMethod", "", "autoSend", false);
  }

  private Map<String, Object> newPassword(String password, List<String> before, boolean initial) {
    return Values.of(
        "hash", hashes.hash(password),
        "history", before,
        "lastChanged", clock.millis(),
        "isInitial", initial);
  }

  private static RuntimeException taken(RequestException e, String message) {
    return e.status() == 409 && "CONFLICT".equals(e.body().get("code"))
        ? new UserException(Type.ALREADY_EXISTS, message, Map.of())
        : e;
  }

  /** Changes fields of the app. */
  public User<T> update(String id, Map<String, Object> patch) {
    if (patch.containsKey("id")) {
      throw new IllegalArgumentException("The id of a user never changes");
    }
    must(write(id, null, patch));
    return get(id);
  }

  /** Removes the user. Their sessions are {@link Sessions#revokeAll another matter}. */
  public void remove(String id) {
    must(rows.removeMany(Map.of("id", id)) > 0);
  }

  private static void must(boolean found) {
    if (!found) {
      throw new UserException(Type.NOT_FOUND);
    }
  }

  /** @param version the one the user has to have still, or null */
  private boolean write(String id, Long version, Map<String, Object> patch) {
    try {
      return rows.updateMany(version == null ? Map.of("id", id) : Map.of("id", id, "version", version), patch)
              .matched()
          > 0;
    } catch (RequestException e) {
      throw taken(e, "Update conflicts with an existing unique value");
    }
  }

  private void account(String id, Object... fields) {
    must(write(id, null, Map.of("account", Values.of(fields))));
  }

  /**
   * Changes a user as they are now: when someone else changes them in between, {@code change} is asked
   * again.
   *
   * @param change the patch, or null for none
   * @return whether something was changed
   */
  boolean change(String id, int retries, Function<User<T>, Map<String, Object>> change) {
    for (int i = 0; i < retries; i++) {
      User<T> user = get(id);
      Map<String, Object> patch = change.apply(user);
      if (patch == null) {
        return false;
      }
      if (write(id, user.version(), patch)) {
        return true;
      }
    }
    throw new UserException(Type.BUSY);
  }

  private boolean change(String id, Function<User<T>, Map<String, Object>> change) {
    return change(id, RETRIES, change);
  }

  // ── Sign in ───────────────────────────────────────────────────────────────

  /** When wrong passwords and codes lock an account. */
  public Lockout lockout() {
    return lockout;
  }

  /**
   * Signs a user in with their password.
   *
   * <p>Where {@link SignIn#factorDue}, that is half of it: ask for the second factor before there is a
   * session.
   *
   * <p>A lock set with {@link #lock} is told to the right password only: a wrong one is {@code
   * INVALID_CREDENTIALS}, and so is every one once as many wrong ones as {@link Lockout} allows were tried
   * during the lock.
   *
   * @param handle their name, address or number
   * @throws UserException {@code NOT_FOUND}, {@code INACTIVE}, {@code LOCKED} or {@code
   *     INVALID_CREDENTIALS}. All take the same time. Tell clients the same as well: which one it was says
   *     who has an account
   */
  public SignIn<T> login(String handle, String password) {
    SignIn<T> out = check(handle, password, lockout);
    recordLogin(out.user().id(), out.factorDue());
    return new SignIn<>(get(out.user().id()), out.factorDue(), out.first());
  }

  /**
   * As {@link #login}, for a sign-in that is not done with the password: {@link #recordLogin} is to
   * follow when it is.
   *
   * @param lockout another one than usual
   */
  public SignIn<T> check(String handle, String password, Lockout lockout) {
    noTransaction();
    Attempt<T> attempt;
    try {
      attempt = attempt(findByHandle(handle).map(User::id).orElse(NOBODY), lockout, true);
    } catch (UserException e) {
      if (e.type() != Type.BUSY) {
        hashes.matches(password, noHash());
      }
      throw e;
    }
    User<T> user = attempt.user;
    if (!isPassword(password, user)) {
      hashes.evenOut(password, user.hash());
      throw failed(attempt, Type.INVALID_CREDENTIALS);
    }
    release(attempt);
    if (attempt.lockedByHand) {
      throw locked(user);
    }
    strengthen(user, password);
    return new SignIn<>(user, user.hasFactor(), user.lastLogin() == 0);
  }

  /** (an empty one is of nobody, also where a hash of it is stored) */
  private boolean isPassword(String password, User<T> user) {
    return hashes.matches(password, user.hash()) && !password.isEmpty();
  }

  private String noHash() {
    String out = noHash;
    if (out == null) {
      out = hashes.hash(hashes.random(16));
      noHash = out;
    }
    return out;
  }

  private void noTransaction() {
    if (database.inTransaction()) {
      throw new IllegalStateException(
          "Passwords and codes cannot be checked in a transaction: if it is rolled back, the attempt is "
              + "not counted, and they could be tried without end. Call this outside of @Transactional");
    }
  }

  /**
   * The checks before a password, for a user who has shown in another way who they are.
   *
   * @throws UserException {@code NOT_FOUND}, {@code INACTIVE} or {@code LOCKED}
   */
  public User<T> checkCanSignIn(String id) {
    User<T> user = get(id);
    if (!user.active()) {
      throw new UserException(Type.INACTIVE);
    }
    if (!user.locked()) {
      return user;
    }
    boolean lifted =
        change(
            id,
            now -> {
              if (!now.locked()) {
                return null;
              }
              if (holds(now)) {
                throw locked(now);
              }
              return Map.of("account", unlocked());
            });
    return lifted ? get(id) : user;
  }

  /**
   * Notes that the user has signed in.
   *
   * @param factorDue keeps the number of failed attempts, as long as the second factor is not checked
   */
  public void recordLogin(String id, boolean factorDue) {
    Map<String, Object> account = Values.of("lastLogin", clock.millis());
    if (!factorDue) {
      account.put("failedLoginAttempts", 0);
    }
    write(id, null, Map.of("account", account));
  }

  /**
   * Checks the password of a user who is signed in already, before something important. Wrong ones count
   * as those of {@link #login} do.
   *
   * @throws UserException {@code INVALID_CREDENTIALS}, {@code LOCKED}, {@code INACTIVE} or {@code
   *     NOT_FOUND}
   */
  public User<T> reauthenticate(String id, String password) {
    noTransaction();
    Attempt<T> attempt = attempt(id, lockout, true);
    if (!isPassword(password, attempt.user)) {
      throw failed(attempt, Type.INVALID_CREDENTIALS);
    }
    release(attempt);
    if (attempt.lockedByHand) {
      throw locked(attempt.user);
    }
    return attempt.user;
  }

  private Attempt<T> attempt(String id, Lockout lockout) {
    return attempt(id, lockout, false);
  }

  /**
   * Counts an attempt, and locks the account with the last one allowed: a right one takes that back.
   *
   * @param password whether it is one with a password: then a lock set by hand is left to the caller, who
   *     tells it to the right one only. Once all attempts are used up, no password is looked at: the two
   *     answers would let a stranger search for it
   */
  private Attempt<T> attempt(String id, Lockout lockout, boolean password) {
    List<Attempt<T>> out = new ArrayList<>();
    change(
        id,
        Attempt.retries(lockout),
        user -> {
          out.clear();
          if (!user.active()) {
            throw new UserException(Type.INACTIVE);
          }
          boolean counts = lockout.attempts() > 0;
          if (isLocked(user)) {
            if (!password || user.lockedByAttempts()) {
              throw locked(user);
            }
            if (counts && user.failedAttempts() >= lockout.attempts()) {
              throw new UserException(Type.INVALID_CREDENTIALS);
            }
            out.add(new Attempt<>(user, counts, lockout, null, true));
            return counts
                ? Map.of("account", Map.of("failedLoginAttempts", user.failedAttempts() + 1))
                : null;
          }
          Map<String, Object> account = user.locked() ? unlocked() : new LinkedHashMap<>();
          Long ends = null;
          if (counts) {
            long failed = (user.locked() ? 0 : user.failedAttempts()) + 1;
            account.put("failedLoginAttempts", failed);
            if (failed >= lockout.attempts()) {
              ends = lockout.time().isZero() ? 0 : clock.millis() + lockout.time().toMillis();
              account.put("locked", true);
              account.put("lockReason", User.tooMany());
              account.put("lockEnds", ends);
            }
          }
          out.add(new Attempt<>(user, counts, lockout, ends, false));
          return account.isEmpty() ? null : Map.of("account", account);
        });
    return out.get(0);
  }

  /** The attempt was right. */
  private void release(Attempt<T> attempt) {
    if (!attempt.counted) {
      return;
    }
    change(
        attempt.user.id(),
        attempt.retries(),
        user -> {
          long failed = user.failedAttempts() - 1;
          if (failed < 0) {
            return null;
          }
          boolean unlock =
              user.lockedByAttempts()
                  && (failed < attempt.lockout.attempts()
                      || attempt.lockEnds != null && attempt.lockEnds == user.lockEnds());
          Map<String, Object> account = unlock ? unlocked() : new LinkedHashMap<>();
          account.put("failedLoginAttempts", failed);
          return Map.of("account", account);
        });
  }

  /** The attempt was wrong. */
  private UserException failed(Attempt<T> attempt, Type type) {
    if (!attempt.counted) {
      write(
          attempt.user.id(), null, Map.of("account", Map.of("failedLoginAttempts", Map.of("$inc", 1))));
    }
    return attempt.lockEnds == null
        ? new UserException(type)
        : new UserException(type, Map.of("lockEnds", attempt.lockEnds));
  }

  // ── Locks ─────────────────────────────────────────────────────────────────

  private static Map<String, Object> unlocked() {
    return Values.of("locked", false, "lockReason", "", "lockEnds", 0, "failedLoginAttempts", 0);
  }

  /**
   * @return what lifts a lock that is over; empty without one
   * @throws UserException {@code INACTIVE} or {@code LOCKED}
   */
  Map<String, Object> usable(User<T> user) {
    if (!user.active()) {
      throw new UserException(Type.INACTIVE);
    }
    if (user.locked() && holds(user)) {
      throw locked(user);
    }
    return user.locked() ? unlocked() : new LinkedHashMap<>();
  }

  private boolean holds(User<T> user) {
    return !(user.lockEnds() > 0 && user.lockEnds() < clock.millis());
  }

  private static UserException locked(User<?> user) {
    return new UserException(
        Type.LOCKED, Map.of("reason", user.lockReason(), "lockEnds", user.lockEnds()));
  }

  /** Whether the user cannot sign in for now. A lock whose time is over is none. */
  public boolean isLocked(User<T> user) {
    return user.locked() && holds(user);
  }

  /** Whether somebody locked the account, and not the failed attempts of whoever tries passwords. */
  public boolean isLockedByHand(User<T> user) {
    return isLocked(user) && !user.lockedByAttempts();
  }

  /**
   * Locks an account. The failed attempts start over: they are how many passwords are looked at during the
   * lock.
   *
   * @param time how long, or null until {@link #unlock}
   */
  public void lock(String id, String reason, Duration time) {
    account(
        id,
        "locked", true,
        "lockReason", reason,
        "lockEnds", time == null || time.isZero() ? 0 : clock.millis() + time.toMillis(),
        "failedLoginAttempts", 0);
  }

  public void unlock(String id) {
    must(write(id, null, Map.of("account", unlocked())));
  }

  /** Lets the user sign in. */
  public void activate(String id) {
    active(id, true, null);
  }

  /** @param verifiedEmail an address the user has just shown to be theirs */
  public void activate(String id, String verifiedEmail) {
    active(id, true, verifiedEmail);
  }

  /**
   * Keeps the user from signing in, and their sessions from being renewed. {@link Sessions#revokeAll}
   * ends those at once.
   */
  public void deactivate(String id) {
    active(id, false, null);
  }

  private void active(String id, boolean active, String verifiedEmail) {
    Map<String, Object> account = Values.of("active", active);
    if (verifiedEmail != null) {
      account.put("verifiedEmail", verifiedEmail);
    }
    if (get(id).pendingSignup()) {
      account.put("pendingSignup", null);
    }
    must(write(id, null, Map.of("account", account)));
  }

  /** Notes an address the user has shown to be theirs: a link or a code sent there came back. */
  public void setVerifiedEmail(String id, String email) {
    account(id, "verifiedEmail", email);
  }

  /**
   * Where to tell the user what happens to their account: the address they have shown to be theirs, else
   * that of a confirmed second factor, else the field with {@code @aooth.user.email}, else null.
   */
  public String emailOf(User<T> user) {
    if (user.verifiedEmail() != null) {
      return user.verifiedEmail();
    }
    for (SecondFactor factor : user.factors()) {
      if (factor.name().equals(SecondFactor.EMAIL)
          && factor.confirmed()
          && Values.text(factor.value()) != null) {
        return factor.value();
      }
    }
    return emailField == null ? null : Values.text(user.values().get(emailField));
  }

  // ── Passwords ─────────────────────────────────────────────────────────────

  /** Keeps the password of a weaker hash with a new one. */
  private void strengthen(User<T> user, String password) {
    if (!hashes.weaker(user.hash())) {
      return;
    }
    try {
      String hash = hashes.hash(password);
      change(
          user.id(),
          now -> user.hash().equals(now.hash()) ? Map.of("password", Map.of("hash", hash)) : null);
    } catch (UserException e) {
      // (the next sign-in tries again)
    }
  }

  /**
   * Changes the password of a user who knows the current one. Wrong ones count as those of {@link #login}
   * do. Their devices need a second factor again.
   *
   * @return the {@link User#passwordChanged} of the new one
   * @throws UserException as {@link #reauthenticate} and {@link #setPassword}
   */
  public long changePassword(String id, String current, String next) {
    User<T> user = reauthenticate(id, current);
    Map<String, Object> password = checked(user, next);
    // (another new one in the meantime stays: whoever set it did not know this one)
    if (!change(
        id,
        now ->
            now.hash().equals(user.hash())
                ? untrusted(now, Values.of("password", password))
                : null)) {
      throw new UserException(Type.INVALID_CREDENTIALS);
    }
    return changed(password);
  }

  private static long changed(Map<String, Object> password) {
    return ((Number) password.get("lastChanged")).longValue();
  }

  /**
   * Gives a user a new password: after a recovery, or by an administrator. Their devices need a second
   * factor again.
   *
   * @return the {@link User#passwordChanged} of the new one
   * @throws UserException {@code POLICY_VIOLATION}, {@code PASSWORD_IN_HISTORY} or {@code NOT_FOUND}
   */
  public long setPassword(String id, String next) {
    return set(get(id), next);
  }

  /**
   * Gives a user a new password in place of one that was changed at this time: for a form that waited.
   *
   * @param changed the {@link User#passwordChanged} of when the user was allowed to
   * @return the {@link User#passwordChanged} of the new one; nothing when there is another new password
   *     meanwhile: that one stays
   * @throws UserException as {@link #setPassword(String, String)}
   */
  public OptionalLong setPassword(String id, String next, long changed) {
    Map<String, Object> password = checked(get(id), next);
    boolean done =
        change(
            id,
            user ->
                user.passwordChanged() == changed
                    ? untrusted(user, Values.of("password", password))
                    : null);
    return done ? OptionalLong.of(changed(password)) : OptionalLong.empty();
  }

  private long set(User<T> user, String next) {
    Map<String, Object> password = checked(user, next);
    write(user.id(), null, untrusted(user, Values.of("password", password)));
    return changed(password);
  }

  static Map<String, Object> untrusted(User<?> user, Map<String, Object> patch) {
    if (!user.trustedDevices().isEmpty()) {
      patch.put("trustedDevices", List.of());
    }
    return patch;
  }

  private Map<String, Object> checked(User<T> user, String next) {
    checkRules(next);
    if (next.isEmpty()) {
      throw new UserException(Type.POLICY_VIOLATION, Map.of("policies", List.of()));
    }
    List<String> before = user.hashes();
    // (side by side: each takes its time)
    if (before.parallelStream().anyMatch(hash -> hashes.matches(next, hash))) {
      throw new UserException(Type.PASSWORD_IN_HISTORY);
    }
    return newPassword(next, before.stream().limit(history).toList(), false);
  }

  /**
   * Checks a password by the rules.
   *
   * @throws UserException {@code POLICY_VIOLATION} with {@code policies} in its details
   */
  public void checkRules(String password) {
    List<Object> all = new ArrayList<>();
    List<String> wrong = new ArrayList<>();
    for (PasswordRule rule : rules) {
      boolean passed = rule.allows(password);
      all.add(rule.told(passed));
      if (!passed) {
        wrong.add(rule.message());
      }
    }
    if (!wrong.isEmpty()) {
      throw new UserException(Type.POLICY_VIOLATION, String.join("; ", wrong), Map.of("policies", all));
    }
  }

  /** The rules a form can check itself: {@code {rule, description, errorMessage, code?, params?}}. */
  public List<Map<String, Object>> sentRules() {
    return rules.stream().map(PasswordRule::sent).filter(rule -> rule != null).toList();
  }

  /** Whether the password has to be changed by now. */
  public boolean passwordExpired(User<T> user) {
    return maxAge > 0 && user.passwordChanged() > 0 && clock.millis() - user.passwordChanged() > maxAge;
  }

  // ── Invitations ───────────────────────────────────────────────────────────

  private static boolean invited(User<?> user, String nonce) {
    return user.invited() && (user.inviteNonce() == null || user.inviteNonce().equals(nonce));
  }

  /**
   * Stores someone who is invited: they have no password yet, and {@link #acceptInvitation} and {@link
   * #activate} let them sign in. Their address is stored as in {@link #signUp(String, Map)}.
   *
   * @param nonce the mark of the link they get
   * @param by who invites them, or null
   * @param about what the app wants to know of the invitation, as a text, or null
   * @param fields those of the app
   * @throws UserException {@code ALREADY_EXISTS}
   */
  public User<T> invite(
      String email, String nonce, String by, String about, Map<String, Object> fields) {
    return create(
        email,
        null,
        withAddress(fields, email),
        Values.of(
            "pendingInvitation", true, "inviteNonce", nonce, "invitedBy", by, "inviteContext", about));
  }

  /**
   * Notes that an invitation was accepted.
   *
   * @param nonce the mark of the link that was opened
   * @return false when it was accepted already, or replaced by a newer one: then nothing happens
   */
  public boolean acceptInvitation(String id, String nonce) {
    return change(
        id,
        user ->
            invited(user, nonce)
                ? Map.of(
                    "account",
                    Values.of("pendingInvitation", false, "invitedBy", null, "inviteContext", null))
                : null);
  }

  /**
   * Sets the first password of someone invited, and with it ends the link: it has a new mark then.
   *
   * @param next the new mark
   * @return the {@link User#passwordChanged} of the password; nothing when the link is no longer good, or
   *     was used
   * @throws UserException as {@link #setPassword}
   */
  public OptionalLong claimInvitation(String id, String nonce, String next, String password) {
    Map<String, Object> value = checked(get(id), password);
    boolean done =
        change(
            id,
            user ->
                invited(user, nonce) && user.initialPassword()
                    ? untrusted(
                        user, Values.of("password", value, "account", Map.of("inviteNonce", next)))
                    : null);
    return done ? OptionalLong.of(changed(value)) : OptionalLong.empty();
  }

  /**
   * Changes someone invited on behalf of their link.
   *
   * @return false when the link is no longer good: then nothing is changed
   */
  public boolean updateInvited(String id, String nonce, Function<User<T>, Map<String, Object>> change) {
    return change(id, user -> invited(user, nonce) ? change.apply(user) : null);
  }

  /**
   * Gives someone invited the name they have chosen to sign in with. The address they were invited by stays
   * in the field with {@code @aooth.user.email}, if there is one and the app has not filled it.
   *
   * @return false when the link is no longer good: then nothing is changed
   * @throws UserException {@code ALREADY_EXISTS}
   */
  public boolean chooseUsername(String id, String nonce, String username) {
    try {
      return chooseUsername(id, nonce, username, emailField);
    } catch (UserException e) {
      if (e.type() != Type.ALREADY_EXISTS || emailField == null) {
        throw e;
      }
      // (it may be the address that someone else has by now)
      return chooseUsername(id, nonce, username, null);
    }
  }

  private boolean chooseUsername(String id, String nonce, String username, String emailField) {
    return updateInvited(
        id,
        nonce,
        user -> {
          Map<String, Object> out = Values.of("username", username);
          if (emailField != null
              && user.values().get(emailField) == null
              && user.username().contains("@")) {
            out.put(emailField, user.username());
          }
          return out;
        });
  }

  /**
   * Adds a confirmed second factor of someone invited, on behalf of their link.
   *
   * @param first whether it is the one to ask for first
   * @return false when the link is no longer good: then nothing is changed
   */
  public boolean addInvitedFactor(String id, String nonce, SecondFactor factor, boolean first) {
    return updateInvited(
        id,
        nonce,
        user -> {
          List<Map<String, Object>> methods = new ArrayList<>(without(user, factor.name()));
          methods.add(factor.toMap());
          Map<String, Object> mfa = Values.of("methods", methods);
          if (first) {
            mfa.put("defaultMethod", factor.name());
          }
          Map<String, Object> out = Values.of("mfa", mfa);
          if (factor.name().equals(SecondFactor.EMAIL)) {
            out.put("account", Map.of("verifiedEmail", factor.value()));
          }
          return out;
        });
  }

  /**
   * Invites someone again. Passkeys and recovery codes of an earlier link are removed. If a link has set a
   * password already, everything starts over: without password, second factors and devices.
   *
   * @param patch the new mark {@code account.inviteNonce}, and what else changes
   * @return false when the invitation was accepted: then nothing is changed
   */
  public boolean refreshInvitation(String id, Map<String, Object> patch) {
    Map<String, Object> initial = newPassword(hashes.random(16), List.of(), true);
    return change(
        id,
        user -> {
          if (!user.invited()) {
            return null;
          }
          Map<String, Object> out = new LinkedHashMap<>(patch);
          if (user.hasPasskey()) {
            // (of whoever had an earlier link: each one is enough to sign in)
            out.put("passkeys", List.of());
          }
          if (user.recoveryCodes() > 0) {
            out.put("recoveryCodes", List.of());
          }
          if (user.initialPassword()) {
            return out;
          }
          out.put("password", initial);
          out.put("mfa", noFactors());
          out.put("account", Values.with(Values.map(patch.get("account")), "verifiedEmail", null));
          return untrusted(user, out);
        });
  }

  /**
   * Takes an invitation back: the user is removed.
   *
   * @return false when it was accepted, or changed at the same time: then they stay
   */
  public boolean revokeInvitation(String id) {
    String mark = token();
    // (whoever accepts it now comes too late)
    if (!change(id, user -> user.invited() ? Map.of("account", Map.of("inviteNonce", mark)) : null)) {
      return false;
    }
    User<T> user = find(id).orElse(null);
    return user != null
        && user.invited()
        && mark.equals(user.inviteNonce())
        && rows.removeMany(Map.of("id", id, "version", user.version())) > 0;
  }

  // ── Second factors ────────────────────────────────────────────────────────

  private boolean changeFactors(
      String id, Function<User<T>, List<Map<String, Object>>> change) {
    return change(
        id,
        user -> {
          List<Map<String, Object>> next = change.apply(user);
          Map<String, Object> mfa = Values.of("methods", next);
          String chosen = user.defaultFactor();
          if (chosen != null
              && !chosen.equals(Passkeys.FACTOR)
              && next.stream().noneMatch(one -> chosen.equals(one.get("name")))) {
            mfa.put("defaultMethod", "");
          }
          Map<String, Object> patch = Values.of("mfa", mfa);
          // (those there are did not show a second factor: none was asked for)
          if (user.factors().stream().noneMatch(SecondFactor::confirmed)
              && next.stream().anyMatch(one -> Values.is(one.get("confirmed")))) {
            untrusted(user, patch);
          }
          return RecoveryCodes.dropped(user, patch, next, user.passkeyMaps());
        });
  }

  /** Adds a second factor, or replaces the one of its name. */
  public void addFactor(String id, SecondFactor factor) {
    changeFactors(
        id,
        user -> {
          List<Map<String, Object>> out = new ArrayList<>(without(user, factor.name()));
          out.add(factor.toMap());
          return out;
        });
  }

  private static List<Map<String, Object>> without(User<?> user, String name) {
    return user.factorMaps().stream().filter(one -> !name.equals(one.get("name"))).toList();
  }

  /**
   * Notes that a second factor works.
   *
   * @throws UserException {@code MFA_NOT_CONFIGURED} when there is none of that name
   */
  public void confirmFactor(String id, String name) {
    changeFactors(id, user -> each(user, name, one -> Values.with(one, "confirmed", true)));
  }

  private static List<Map<String, Object>> each(
      User<?> user, String name, UnaryOperator<Map<String, Object>> change) {
    if (user.factorMaps().stream().noneMatch(one -> name.equals(one.get("name")))) {
      throw new UserException(Type.MFA_NOT_CONFIGURED);
    }
    return user.factorMaps().stream()
        .map(one -> name.equals(one.get("name")) ? change.apply(one) : one)
        .toList();
  }

  public void removeFactor(String id, String name) {
    removeFactor(id, name, user -> true);
  }

  /**
   * Removes a factor if the user, as they are at that moment, may be without it. Tells whether it did.
   */
  public boolean removeFactor(String id, String name, Predicate<User<T>> may) {
    boolean[] out = new boolean[1];
    changeFactors(
        id,
        user -> {
          out[0] = may.test(user);
          return out[0] ? without(user, name) : user.factorMaps();
        });
    return out[0];
  }

  /**
   * @param name the factor to ask for first, {@link Passkeys#FACTOR} for the passkeys, or null for none
   * @throws UserException {@code MFA_NOT_CONFIGURED}
   */
  public void setDefaultFactor(String id, String name) {
    change(
        id,
        user -> {
          if (name != null && !(name.equals(Passkeys.FACTOR) && user.hasPasskey())) {
            each(user, name, one -> one);
          }
          return Map.of("mfa", Values.of("defaultMethod", name == null ? "" : name, "autoSend", false));
        });
  }

  /** @param send whether a code is sent without asking */
  public void setSendsAtOnce(String id, boolean send) {
    must(write(id, null, Map.of("mfa", Map.of("autoSend", send))));
  }

  /**
   * Checks the code of the confirmed authenticator app. Wrong ones count together with wrong passwords,
   * and each code is good once.
   *
   * @throws UserException {@code MFA_INVALID}, {@code MFA_NOT_CONFIGURED}, or as {@link #checkCanSignIn}
   */
  public void verifyTotp(String id, String code) {
    noTransaction();
    if (totp(checkCanSignIn(id), true) == null) {
      throw new UserException(Type.MFA_NOT_CONFIGURED);
    }
    Attempt<T> attempt = attempt(id, lockout);
    Map<String, Object> factor = totp(attempt.user, true);
    Long window =
        factor == null ? null : Totp.matching((String) factor.get("value"), code, clock);
    if (window == null || used(factor, window)) {
      throw failed(attempt, Type.MFA_INVALID);
    }
    boolean good =
        change(
            id,
            attempt.retries(),
            user -> {
              Map<String, Object> now = totp(user, true);
              // (not another app that was set up in between, either)
              if (now == null || !factor.get("value").equals(now.get("value")) || used(now, window)) {
                return null;
              }
              Map<String, Object> patch =
                  Values.of(
                      "mfa",
                      Map.of(
                          "methods",
                          user.factorMaps().stream()
                              .map(one -> one == now ? Values.with(one, "lastUsedWindow", window) : one)
                              .toList()));
              return startsOver(user, patch);
            });
    if (!good) {
      throw failed(attempt, Type.MFA_INVALID);
    }
  }

  /** (both factors were right: the count they share starts again, and a lock that only it has set ends) */
  private static Map<String, Object> startsOver(User<?> user, Map<String, Object> patch) {
    if (user.lockedByAttempts()) {
      patch.put("account", unlocked());
    } else if (user.failedAttempts() > 0) {
      patch.put("account", Map.of("failedLoginAttempts", 0));
    }
    return patch;
  }

  /** For {@link RecoveryCodes#check}: uses a code up, and gives how many are left. */
  int useRecoveryCode(String id, String hash) {
    noTransaction();
    User<T> before = checkCanSignIn(id);
    if (!before.hasFactor() || before.recoveryCodes() == 0) {
      throw new UserException(Type.MFA_NOT_CONFIGURED);
    }
    Attempt<T> attempt = attempt(id, lockout);
    int[] left = new int[1];
    boolean good =
        change(
            id,
            attempt.retries(),
            user -> {
              List<String> rest =
                  user.recoveryCodeHashes().stream().filter(one -> !one.equals(hash)).toList();
              if (rest.size() == user.recoveryCodes() || !user.hasFactor()) {
                return null;
              }
              left[0] = rest.size();
              return startsOver(user, Values.of("recoveryCodes", rest));
            });
    if (!good) {
      throw failed(attempt, Type.MFA_INVALID);
    }
    return left[0];
  }

  private static boolean used(Map<String, Object> factor, long window) {
    return factor.get("lastUsedWindow") instanceof Number last && window <= last.longValue();
  }

  private static Map<String, Object> totp(User<?> user, boolean confirmed) {
    return user.factorMaps().stream()
        .filter(
            one ->
                SecondFactor.TOTP.equals(one.get("name")) && Values.is(one.get("confirmed")) == confirmed)
        .findFirst()
        .orElse(null);
  }

  /**
   * Checks a code of the authenticator app that is being set up. The right one confirms it.
   *
   * @throws UserException {@code MFA_INVALID} or {@code MFA_NOT_CONFIGURED}
   */
  public void verifyNewTotp(String id, String code) {
    // (checked as it is stored then: one that was set up in between has not been shown)
    changeFactors(
        id,
        user -> {
          Map<String, Object> factor = totp(user, false);
          if (factor == null) {
            throw new UserException(Type.MFA_NOT_CONFIGURED);
          }
          if (Totp.matching((String) factor.get("value"), code, clock) == null) {
            throw new UserException(Type.MFA_INVALID);
          }
          return user.factorMaps().stream()
              .map(one -> one == factor ? Values.with(one, "confirmed", true) : one)
              .toList();
        });
  }

  // ── Devices ───────────────────────────────────────────────────────────────

  /** The time as the users have it. */
  public Clock clock() {
    return clock;
  }

  /** Whether there is a secret for the tokens of devices. */
  public boolean knowsDevices() {
    return deviceSecret != null;
  }

  /**
   * Lets a device sign in without a second factor for some time. Its token is for a cookie.
   *
   * @param ip the address it has to keep, or null
   * @param name what the user knows it by, or null
   */
  public Device trustDevice(String id, String ip, Duration time, String name) {
    Device device = device(raw -> id + "|" + raw + "|" + (ip == null ? "" : ip), ip, time, name);
    change(
        id,
        user -> {
          List<Map<String, Object>> list = new ArrayList<>(live(user, "trustedDevices"));
          list.add(device.toMap());
          return Map.of("trustedDevices", list);
        });
    return device;
  }

  private List<Map<String, Object>> live(User<T> user, String list) {
    long now = clock.millis();
    return user.deviceMaps(list).stream()
        .filter(one -> Values.number(one.get("expiresAt")) > now)
        .toList();
  }

  /** @param ip the address the request comes from, or null */
  public boolean isTrusted(String id, String token, String ip) {
    return (signed(token, raw -> id + "|" + raw + "|")
            || ip != null && signed(token, raw -> id + "|" + raw + "|" + ip))
        && find(id).stream()
            .flatMap(user -> live(user, "trustedDevices").stream())
            .anyMatch(
                one ->
                    token.equals(one.get("token")) && (one.get("ip") == null || one.get("ip").equals(ip)));
  }

  /** Has the device show a second factor again. */
  public void distrustDevice(String id, String token) {
    if (find(id).isEmpty()) {
      return;
    }
    change(
        id,
        user -> {
          List<Map<String, Object>> list = user.deviceMaps("trustedDevices");
          List<Map<String, Object>> rest =
              list.stream().filter(one -> !token.equals(one.get("token"))).toList();
          return rest.size() == list.size() ? null : Map.of("trustedDevices", rest);
        });
  }

  /**
   * Notes that a device was used to sign in: the next time there it is not a new one. It allows nothing.
   *
   * @param most how many are kept: those not seen for the longest time go
   */
  public Device seeDevice(String id, String ip, Duration time, String name, int most) {
    Device device = device(raw -> "seen|" + id + "|" + raw, ip, time, name);
    change(
        id,
        user -> {
          List<Map<String, Object>> list = new ArrayList<>(user.deviceMaps("seenDevices"));
          list.add(device.toMap());
          if (list.size() > most) {
            long now = clock.millis();
            list.removeIf(one -> Values.number(one.get("expiresAt")) <= now);
          }
          if (list.size() > most) {
            list.sort(Comparator.comparingLong(one -> Values.number(one.get("expiresAt"))));
            list = list.subList(list.size() - most, list.size());
          }
          return Map.of("seenDevices", list);
        });
    return device;
  }

  /** Whether the user has signed in from a device before; that is remembered for {@code time} from now. */
  public boolean isSeen(String id, String token, Duration time) {
    if (!signed(token, raw -> "seen|" + id + "|" + raw) || find(id).isEmpty()) {
      return false;
    }
    return change(
        id,
        user -> {
          Map<String, Object> found =
              live(user, "seenDevices").stream()
                  .filter(one -> token.equals(one.get("token")))
                  .findFirst()
                  .orElse(null);
          return found == null
              ? null
              : Map.of(
                  "seenDevices",
                  user.deviceMaps("seenDevices").stream()
                      .map(
                          one ->
                              one == found
                                  ? Values.with(one, "expiresAt", clock.millis() + time.toMillis())
                                  : one)
                      .toList());
        });
  }

  /** Forgets where the user has signed in from. */
  public void forgetDevices(String id) {
    write(id, null, Map.of("seenDevices", List.of()));
  }

  private Device device(UnaryOperator<String> signedText, String ip, Duration time, String name) {
    byte[] bytes = new byte[32];
    RANDOM.nextBytes(bytes);
    String raw = HexFormat.of().formatHex(bytes);
    long now = clock.millis();
    return new Device(raw + "." + sign(signedText.apply(raw)), ip, now, now + time.toMillis(), name);
  }

  private boolean signed(String token, UnaryOperator<String> signedText) {
    int dot = token.lastIndexOf('.');
    return dot > 0
        && MessageDigest.isEqual(
            PasswordHashes.utf8(token.substring(dot + 1)),
            PasswordHashes.utf8(sign(signedText.apply(token.substring(0, dot)))));
  }

  private String sign(String text) {
    if (deviceSecret == null) {
      throw new IllegalStateException("Devices need a secret: Users.of(…).deviceSecret(…)");
    }
    return HexFormat.of().formatHex(Hmac.sha256(deviceSecret, PasswordHashes.utf8(text)));
  }

  private static String token() {
    return Hmac.token();
  }
}
