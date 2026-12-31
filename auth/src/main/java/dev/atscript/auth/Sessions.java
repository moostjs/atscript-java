package dev.atscript.auth;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The sessions of users: an access token for each request, and a refresh token for the next one.
 *
 * <pre>{@code
 * Sessions sessions =
 *     Sessions.in(new TableSessions(AppSession.TYPE, database))
 *         .accessTime(Duration.ofMinutes(15))
 *         .refresh(Refresh.sliding(Duration.ofDays(14)))
 *         .build();
 *
 * Tokens tokens = sessions.start(user.id());
 * Optional<Session> session = sessions.look(tokens.access());
 * }</pre>
 *
 * <p>The table has hashes of the tokens: whoever reads it cannot use them. May be shared between threads.
 */
public final class Sessions {
  /** What the store has instead of tokens. */
  public enum Keys {
    HASHES,
    /** Hashes, and tokens from before there were hashes: until the last of those is over. */
    MIGRATING,
    /** The tokens themselves, for a table shared with a server that keeps them so. */
    TOKENS
  }

  /** When it is noted that a session is used. */
  public enum Seen {
    NEVER,
    /** With a refresh, which costs nothing. A token that is never refreshed has no time then. */
    REFRESH,
    /** With a refresh, and with a request if the time noted is five minutes old: a write for each token. */
    REQUEST
  }

  private static final System.Logger LOG = System.getLogger(Sessions.class.getName());

  /** The kind of someone who signed in. */
  public static final String SESSION = "session";

  /** Of what the TypeScript library stores for a session that an app has not picked up yet. */
  static final String RESERVED = "reserved";

  /** The most often a list is read again while new tokens appear in it. */
  private static final int PASSES = 8;

  /** How old the time of {@link Seen#REQUEST} gets, in milliseconds. */
  private static final long SEEN_EVERY = 300_000;

  private static final String SEALED = "enc1.";
  /** An id of a session with the time in it. */
  private static final Pattern TIMED =
      Pattern.compile(
          "[\\da-f]{8}-[\\da-f]{4}-7[\\da-f]{3}-[89ab][\\da-f]{3}-[\\da-f]{12}", Pattern.CASE_INSENSITIVE);

  private static final Pattern HASH = Pattern.compile("[0-9a-fA-F]{64}");
  private static final Pattern OLD_TOKEN =
      Pattern.compile("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}");
  private static final SecureRandom RANDOM = new SecureRandom();

  // (names of @aooth/auth, in the metadata of a token)
  static final String KIND = "credentialKind";
  private static final String CLIENT = "authzClientId";
  private static final String ACCESS_TIME = "accessTtl";
  private static final String ROTATION = "refreshRotation";
  private static final String GRACE = "rotationGraceMs";

  private record Cached(Credential credential, long until) {}

  private final SessionStore store;
  private final long accessTime;
  private final Refresh refresh;
  private final int most;
  private final boolean endOldest;
  private final Keys keys;
  private final Seen seen;
  private final long seenEvery;
  private final long cacheTime;
  private final int cacheSize;
  private final Consumer<Credential> onReuse;
  private final Clock clock;
  private final Map<String, Cached> cache = new ConcurrentHashMap<>();

  /** Whether the last use could not be written, and the log says so already. */
  private volatile boolean unseen;

  /** Moves with each token that is revoked: what was read before is not kept then. */
  private final AtomicLong revoked = new AtomicLong();

  /** How sessions are kept. */
  public static final class Builder {
    private final SessionStore store;
    private Duration accessTime = Duration.ofHours(1);
    private Refresh refresh;
    private int most;
    private boolean endOldest;
    private Keys keys = Keys.HASHES;
    private Seen seen = Seen.NEVER;
    private long seenEvery = SEEN_EVERY;
    private Duration cacheTime = Duration.ZERO;
    private int cacheSize = 10_000;
    private Consumer<Credential> onReuse = one -> {};
    private Clock clock = Clock.systemUTC();

    private Builder(SessionStore store) {
      this.store = store;
    }

    /** How long an access token is good: an hour, unless this says otherwise. */
    public Builder accessTime(Duration time) {
      this.accessTime = positive(time);
      return this;
    }

    /** Gives refresh tokens. Without them a session is over with its access token. */
    public Builder refresh(Refresh refresh) {
      this.refresh = refresh;
      return this;
    }

    /**
     * How many sessions a user may have. Tokens of another kind do not count.
     *
     * @param endOldest whether the one that began first ends for a new one; else there is no new one while
     *     so many have an access token that is good
     */
    public Builder atMost(int sessions, boolean endOldest) {
      if (sessions < 1) {
        throw new IllegalArgumentException("A user has to be allowed one session at least");
      }
      this.most = sessions;
      this.endOldest = endOldest;
      return this;
    }

    public Builder keys(Keys keys) {
      this.keys = keys;
      return this;
    }

    /** Whether {@link SessionInfo#lastSeenAt} is noted: never, unless this says otherwise. */
    public Builder seen(Seen seen) {
      this.seen = seen;
      this.seenEvery = SEEN_EVERY;
      return this;
    }

    /**
     * As {@link Seen#REQUEST} with a time of your own.
     *
     * @param every how old the time noted may get; zero writes with each request
     */
    public Builder seen(Duration every) {
      if (every.isNegative()) {
        throw new IllegalArgumentException("The time between two notes cannot be " + every);
      }
      this.seen = Seen.REQUEST;
      this.seenEvery = every.toMillis();
      return this;
    }

    /**
     * Remembers for a short time that a token is good, instead of asking the store with each request. On
     * other servers a session that was ended goes on for that long.
     *
     * @param tokens how many at most
     */
    public Builder cache(Duration time, int tokens) {
      this.cacheTime = positive(time);
      this.cacheSize = tokens;
      return this;
    }

    /** Is told of a refresh token that was used again after its time, before the session ends. */
    public Builder onReuse(Consumer<Credential> told) {
      this.onReuse = told;
      return this;
    }

    public Builder clock(Clock clock) {
      this.clock = clock;
      return this;
    }

    private static Duration positive(Duration time) {
      if (time.isZero() || time.isNegative()) {
        throw new IllegalArgumentException("A token needs time to be good, not " + time);
      }
      return time;
    }

    public Sessions build() {
      return new Sessions(this);
    }
  }

  public static Builder in(SessionStore store) {
    return new Builder(store);
  }

  private Sessions(Builder set) {
    this.store = set.store;
    this.accessTime = set.accessTime.toMillis();
    this.refresh = set.refresh;
    this.most = set.most;
    this.endOldest = set.endOldest;
    this.keys = set.keys;
    this.seen = set.seen;
    this.seenEvery = set.seenEvery;
    this.cacheTime = set.cacheTime.toMillis();
    this.cacheSize = set.cacheSize;
    this.onReuse = set.onReuse;
    this.clock = set.clock;
  }

  // ── Start ─────────────────────────────────────────────────────────────────

  /** What is special about a session. */
  public static final class Grant {
    private final Map<String, Object> metadata = new LinkedHashMap<>();
    private Map<String, Object> data = Map.of();
    private Long accessTime;
    private Duration refreshTime;
    private boolean noRefresh;

    /** What a list of sessions says about it: {@code ip}, {@code userAgent}, {@code label}. */
    public Grant about(String name, String value) {
      if (value != null) {
        metadata.put(name, value);
      }
      return this;
    }

    /**
     * Fields of the app, for each request to have: columns of the table of sessions. Names of the table's
     * own ones are not allowed.
     */
    public Grant with(Map<String, Object> data) {
      this.data = Map.copyOf(data);
      return this;
    }

    /** Another kind than {@code session}, as {@code pat} for a token a user makes for a script. */
    public Grant kind(String kind) {
      metadata.put(KIND, kind);
      return this;
    }

    /** Another time for the access tokens of this session. */
    public Grant accessTime(Duration time) {
      this.accessTime = Builder.positive(time).toMillis();
      return this;
    }

    /** A refresh token with this time and a fixed end, whatever others have. */
    public Grant refreshTime(Duration time) {
      this.refreshTime = Builder.positive(time);
      return this;
    }

    /** No refresh token, as for a token that is shown once. */
    public Grant noRefresh() {
      this.noRefresh = true;
      return this;
    }
  }

  /** Whether metadata says more than how a session looks in a list. */
  static boolean limits(Map<String, Object> metadata) {
    return List.of(KIND, CLIENT, ACCESS_TIME, ROTATION, GRACE).stream().anyMatch(metadata::containsKey);
  }

  /** Starts a session of a user, who has shown who they are. */
  public Tokens start(String userId) {
    return start(userId, new Grant());
  }

  /** @throws TokenException {@code MAX_CONCURRENT_REACHED} */
  public Tokens start(String userId, Grant grant) {
    if (kindOf(grant.metadata).equals(SESSION)) {
      makeRoom(userId);
    }
    long now = clock.millis();
    Long refreshTime =
        grant.noRefresh
            ? null
            : grant.refreshTime != null
                ? Long.valueOf(grant.refreshTime.toMillis())
                : refresh == null ? null : refresh.time().toMillis();
    Map<String, Object> metadata = new LinkedHashMap<>(grant.metadata);
    if (refreshTime != null && grant.accessTime != null) {
      metadata.put(ACCESS_TIME, grant.accessTime);
    }
    if (!grant.noRefresh && grant.refreshTime != null) {
      metadata.put(ROTATION, "always");
    }
    String sessionId = newId(now);
    long accessEnds = now + (grant.accessTime == null ? accessTime : grant.accessTime);
    // (a time named for the access token alone counts, as for a script: the refresh time is that of others)
    if (refreshTime != null && (grant.refreshTime != null || grant.accessTime == null)) {
      accessEnds = Math.min(accessEnds, fixedEnd(metadata, now + refreshTime));
    }
    String access =
        put(
            new Credential(
                userId, false, now, accessEnds, sessionId, null, 0, null, 0, metadata, grant.data));
    if (refreshTime == null) {
      return new Tokens(userId, access, accessEnds, null, 0);
    }
    long ends = now + refreshTime;
    String next =
        put(new Credential(userId, true, now, ends, sessionId, null, 0, null, 0, metadata, grant.data));
    return new Tokens(userId, access, accessEnds, next, ends);
  }

  private void makeRoom(String userId) {
    if (most == 0) {
      return;
    }
    if (!endOldest) {
      int active = active(userId);
      if (active >= most) {
        throw new TokenException(
            TokenException.Type.MAX_CONCURRENT_REACHED,
            Map.of("userId", userId, "limit", most, "active", active));
      }
      return;
    }
    List<SessionInfo> all = of(userId);
    all.stream()
        .sorted(Comparator.comparingLong(SessionInfo::createdAt))
        .limit(Math.max(0, all.size() - most + 1))
        .forEach(one -> endSession(userId, one.sessionId()));
  }

  private String put(Credential credential) {
    String token = Hmac.token();
    store.put(keyOf(token), credential);
    return token;
  }

  private String keyOf(String token) {
    return keys == Keys.TOKENS ? token : Hmac.fingerprint(token);
  }

  /** What stands for a token where it is shown: its hash. */
  private String idOf(String key) {
    return keys != Keys.TOKENS && HASH.matcher(key).matches() ? key : Hmac.fingerprint(key);
  }

  private String sessionOf(SessionStore.Kept one) {
    return one.credential().sessionId() == null ? idOf(one.key()) : one.credential().sessionId();
  }

  private SessionStore.Kept find(String token) {
    String key = keyOf(token);
    Credential out = store.get(key);
    if (out == null && mayBeOld(token)) {
      key = token;
      out = store.get(key);
    }
    return out == null || out.expiresAt() <= clock.millis() ? null : new SessionStore.Kept(key, out);
  }

  /** (never what looks like a hash: that is what someone has who has read the table) */
  private boolean mayBeOld(String token) {
    return keys == Keys.MIGRATING && OLD_TOKEN.matcher(token).matches();
  }

  // ── Each request ──────────────────────────────────────────────────────────

  /** Whose access token it is, or empty when it is none, over or revoked. */
  public Optional<Session> look(String access) {
    SessionStore.Kept found = remembered(access);
    if (found == null) {
      long before = revoked.get();
      found = find(access);
      if (found == null || found.credential().refresh()) {
        return Optional.empty();
      }
      if (cacheTime > 0 && before == revoked.get()) {
        remember(found);
        if (before != revoked.get()) {
          cache.remove(found.key());
        }
      }
    }
    Credential one = found.credential();
    if (seen == Seen.REQUEST) {
      long now = clock.millis();
      if (one.lastSeenAt() == 0 || now - one.lastSeenAt() >= seenEvery) {
        // (before the write: the next requests may come out of the cache)
        cache.computeIfPresent(
            found.key(), (key, old) -> new Cached(old.credential.seen(now), old.until));
        noteUse(found.key(), now);
      }
    }
    return Optional.of(
        new Session(
            one.userId(), sessionOf(found), idOf(found.key()), kindOf(one.metadata()), one.expiresAt(),
            one.data()));
  }

  /** (a database that cannot be written now still answers who is signed in) */
  private void noteUse(String key, long now) {
    try {
      store.touch(key, now);
      unseen = false;
    } catch (RuntimeException e) {
      if (!unseen) {
        LOG.log(System.Logger.Level.WARNING, "When a session was used last could not be written", e);
      }
      unseen = true;
    }
  }

  private SessionStore.Kept remembered(String access) {
    if (cacheTime == 0) {
      return null;
    }
    String key = keyOf(access);
    Cached out = cache.get(key);
    long now = clock.millis();
    return out == null || out.until <= now || out.credential.expiresAt() <= now
        ? null
        : new SessionStore.Kept(key, out.credential);
  }

  private void remember(SessionStore.Kept one) {
    long now = clock.millis();
    if (cache.size() >= cacheSize) {
      cache.values().removeIf(old -> old.until <= now);
      if (cache.size() >= cacheSize) {
        cache.clear();
      }
    }
    cache.put(one.key(), new Cached(one.credential(), now + cacheTime));
  }

  private static String kindOf(Map<String, Object> metadata) {
    return metadata.get(KIND) instanceof String kind
        ? kind
        : metadata.get(CLIENT) == null ? SESSION : "oauth-client";
  }

  // ── Refresh ───────────────────────────────────────────────────────────────

  /** As {@link #refresh(String, Consumer)} without a check. */
  public Tokens refresh(String token) {
    return refresh(token, one -> {});
  }

  /**
   * Exchanges a refresh token for new tokens. Not to be called in a transaction: when the session ends
   * because a token was stolen, a rollback would bring it back.
   *
   * @param check looks at whose it is first, and throws when the session is not to go on: the user may not
   *     be active any more
   * @throws TokenException {@code INVALID_TOKEN}, or {@code REFRESH_REUSE_DETECTED}: then the session is
   *     over
   */
  public Tokens refresh(String token, Consumer<Credential> check) {
    SessionStore.Kept found = find(token);
    if (found == null || !found.credential().refresh()) {
      throw invalid();
    }
    Credential one = found.credential();
    check.accept(one);
    long now = clock.millis();
    if (rotation(one.metadata()) == Refresh.Rotation.NONE) {
      long ends = accessEnds(one, now);
      String access = put(next(one, false, now, ends, null));
      alive(found.key(), access);
      return new Tokens(one.userId(), access, ends, token, one.expiresAt());
    }
    return one.rotatedAt() == 0 ? rotate(found, token, now) : again(found, token, now);
  }

  private static TokenException invalid() {
    return new TokenException(TokenException.Type.INVALID_TOKEN, Map.of());
  }

  private Refresh.Rotation rotation(Map<String, Object> metadata) {
    if (metadata.get(ROTATION) instanceof String own) {
      return switch (own) {
        case "sliding" -> Refresh.Rotation.SLIDING;
        case "none" -> Refresh.Rotation.NONE;
        default -> Refresh.Rotation.ALWAYS;
      };
    }
    return refresh == null ? Refresh.Rotation.ALWAYS : refresh.rotation();
  }

  private long accessEnds(Credential one, long now) {
    long time = one.metadata().get(ACCESS_TIME) instanceof Number own ? own.longValue() : accessTime;
    return Math.min(now + time, fixedEnd(one.metadata(), one.expiresAt()));
  }

  /**
   * When a session is over whatever its user does: no access token of it is good for longer. With {@link
   * Refresh.Rotation#SLIDING} the end of a refresh token says only when a session nobody uses ends.
   */
  private long fixedEnd(Map<String, Object> metadata, long refreshEnds) {
    return rotation(metadata) == Refresh.Rotation.SLIDING ? Long.MAX_VALUE : refreshEnds;
  }

  /** The token that follows one. */
  private Credential next(Credential one, boolean refresh, long now, long ends, String parent) {
    return new Credential(
        one.userId(), refresh, now, ends, one.sessionId(), parent, 0, null, seen == Seen.NEVER ? 0 : now,
        one.metadata(), one.data());
  }

  private Tokens rotate(SessionStore.Kept found, String token, long now) {
    Credential one = found.credential();
    long ends =
        rotation(one.metadata()) == Refresh.Rotation.SLIDING && refresh != null
            ? now + refresh.time().toMillis()
            : one.expiresAt();
    long accessEnds = accessEnds(one, now);
    String access = put(next(one, false, now, accessEnds, null));
    String next = put(next(one, true, now, ends, keyOf(token)));
    Tokens out = new Tokens(one.userId(), access, accessEnds, next, ends);
    if (!store.rotate(found.key(), one.rotated(now, sealed(out, token)))) {
      // (another request with the same token was faster, or the session has ended)
      revoke(access);
      revoke(next);
      SessionStore.Kept there = find(token);
      if (there == null) {
        throw invalid();
      }
      return again(there, token, now);
    }
    alive(found.key(), access, next);
    return out;
  }

  /** A refresh token that was used before. */
  private Tokens again(SessionStore.Kept found, String token, long now) {
    Credential one = found.credential();
    long grace =
        one.metadata().get(GRACE) instanceof Number own
            ? own.longValue()
            : refresh == null ? 30_000 : refresh.grace().toMillis();
    Tokens next = one.next() == null ? null : opened(one.next(), token);
    if (grace > 0 && now - one.rotatedAt() <= grace && next != null) {
      SessionStore.Kept following = find(next.refresh());
      if (following != null && following.credential().rotatedAt() == 0) {
        return next;
      }
    }
    try {
      onReuse.accept(one);
    } catch (RuntimeException e) {
      // (the session ends all the same)
      LOG.log(System.Logger.Level.ERROR, "The app failed to note that a refresh token was used again", e);
    }
    if (one.sessionId() == null || refresh != null && refresh.endAll()) {
      revokeAll(one.userId());
    } else {
      endSession(one.userId(), one.sessionId());
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("userId", one.userId());
    if (one.sessionId() != null) {
      details.put("sessionId", one.sessionId());
    }
    details.put("rotatedAt", one.rotatedAt());
    throw new TokenException(TokenException.Type.REFRESH_REUSE_DETECTED, details);
  }

  /**
   * The other half of {@link #sweep}: a session that ended while new tokens were made for it takes them
   * along.
   */
  private void alive(String key, String... made) {
    if (store.get(key) == null) {
      for (String token : made) {
        revoke(token);
      }
      throw invalid();
    }
  }

  /** The next tokens, readable only with the one they were given for. */
  private Tokens sealed(Tokens next, String token) {
    if (keys == Keys.TOKENS) {
      return next;
    }
    SecretKeySpec key = key(token);
    return new Tokens(
        next.userId(), seal(key, next.access()), next.accessExpiresAt(), seal(key, next.refresh()),
        next.refreshExpiresAt());
  }

  /** Null where they cannot be read. */
  private static Tokens opened(Tokens next, String token) {
    SecretKeySpec key = key(token);
    String access = open(key, next.access());
    String refresh = open(key, next.refresh());
    return access == null || refresh == null
        ? null
        : new Tokens(next.userId(), access, next.accessExpiresAt(), refresh, next.refreshExpiresAt());
  }

  private static SecretKeySpec key(String token) {
    return new SecretKeySpec(
        Hmac.derive(PasswordHashes.utf8(token), "aooth-refresh-successor"), "AES");
  }

  private static String seal(SecretKeySpec key, String text) {
    try {
      byte[] iv = new byte[12];
      RANDOM.nextBytes(iv);
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, iv));
      byte[] out = cipher.doFinal(PasswordHashes.utf8(text));
      Base64.Encoder encoder = Base64.getUrlEncoder().withoutPadding();
      int body = out.length - 16;
      return SEALED
          + encoder.encodeToString(iv)
          + "."
          + encoder.encodeToString(Arrays.copyOf(out, body))
          + "."
          + encoder.encodeToString(Arrays.copyOfRange(out, body, out.length));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String open(SecretKeySpec key, String text) {
    if (!text.startsWith(SEALED)) {
      return text;
    }
    try {
      String[] parts = text.substring(SEALED.length()).split("\\.", -1);
      Base64.Decoder decoder = Base64.getUrlDecoder();
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, decoder.decode(parts[0])));
      byte[] body = cipher.update(decoder.decode(parts[1]));
      byte[] rest = cipher.doFinal(decoder.decode(parts[2]));
      byte[] start = body == null ? new byte[0] : body;
      byte[] out = Arrays.copyOf(start, start.length + rest.length);
      System.arraycopy(rest, 0, out, start.length, rest.length);
      return new String(out, StandardCharsets.UTF_8);
    } catch (GeneralSecurityException | IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
      return null;
    }
  }

  // ── End ───────────────────────────────────────────────────────────────────

  /** Makes a token useless. The others of its session stay: {@link #endSession} ends it. */
  public void revoke(String token) {
    remove(keyOf(token));
    if (mayBeOld(token)) {
      remove(token);
    }
  }

  private void remove(String key) {
    forget(one -> one.equals(key));
    try {
      store.remove(key);
    } finally {
      forget(one -> one.equals(key));
    }
  }

  private void forget(Predicate<String> which) {
    revoked.incrementAndGet();
    if (!cache.isEmpty()) {
      cache.keySet().removeIf(which);
    }
  }

  private void forgetUser(String userId) {
    revoked.incrementAndGet();
    cache.values().removeIf(one -> one.credential.userId().equals(userId));
  }

  /** Signs a user out everywhere. */
  public void revokeAll(String userId) {
    forgetUser(userId);
    try {
      // (again, for tokens a refresh has stored in between: see sweep)
      for (int pass = 0; pass == 0 || !store.of(userId).isEmpty(); pass++) {
        if (pass > PASSES) {
          throw endless();
        }
        store.removeAll(userId);
      }
    } finally {
      forgetUser(userId);
    }
  }

  /** Ends a session of a user. */
  public void endSession(String userId, String sessionId) {
    sweep(userId, sessionId::equals);
  }

  /**
   * Ends the session a token belongs to: an access token or a refresh token, also one that was used before.
   * One nobody knows ends nothing.
   */
  public void endSessionOf(String token) {
    SessionStore.Kept found = find(token);
    if (found != null) {
      endSession(found.credential().userId(), sessionOf(found));
    }
  }

  /** Ends the sessions of a user but one, and gives how many. */
  public int endOthers(String userId, String sessionId) {
    return sweep(userId, one -> !one.equals(sessionId));
  }

  /**
   * Removes tokens until none is found. A refresh that runs at the same time looks for its own token after
   * it has stored new ones, and takes them back when that is gone: so none can be left.
   */
  private int sweep(String userId, Predicate<String> which) {
    Set<String> out = new HashSet<>();
    for (int pass = 0; ; pass++) {
      List<SessionStore.Kept> found =
          store.toEnd(userId).stream().filter(one -> which.test(sessionOf(one))).toList();
      if (found.isEmpty()) {
        return out.size();
      }
      if (pass == PASSES) {
        throw endless();
      }
      for (SessionStore.Kept one : found) {
        // (nobody was signed in with one that is reserved)
        if (!kindOf(one.credential().metadata()).equals(RESERVED)) {
          out.add(sessionOf(one));
        }
        remove(one.key());
      }
    }
  }

  private static IllegalStateException endless() {
    return new IllegalStateException(
        "The sessions are renewed faster than they can be ended: end them once more");
  }

  // ── List ──────────────────────────────────────────────────────────────────

  /**
   * In how many sessions a user has an access token that is good now. One nobody was at since that ended is
   * not among them, though it may go on with its refresh token.
   */
  public int active(String userId) {
    long now = clock.millis();
    return (int)
        store.of(userId).stream()
            .filter(
                kept -> {
                  Credential one = kept.credential();
                  return !one.refresh()
                      && one.expiresAt() > now
                      && kindOf(one.metadata()).equals(SESSION);
                })
            .map(this::sessionOf)
            .distinct()
            .count();
  }

  /**
   * The sessions of a user, the one used last first.
   *
   * @param kinds which ones, none for {@code session} only
   */
  public List<SessionInfo> of(String userId, String... kinds) {
    Set<String> wanted = kinds.length == 0 ? Set.of(SESSION) : Set.of(kinds);
    Map<String, List<Credential>> tokens = new LinkedHashMap<>();
    for (SessionStore.Kept kept : store.of(userId)) {
      tokens.computeIfAbsent(sessionOf(kept), id -> new ArrayList<>()).add(kept.credential());
    }
    List<SessionInfo> out = new ArrayList<>();
    tokens.forEach(
        (id, all) -> {
          SessionInfo one = info(id, userId, all);
          if (one != null && wanted.contains(one.kind())) {
            out.add(one);
          }
        });
    return out.stream()
        .sorted(
            Comparator.comparingLong(
                    (SessionInfo one) -> one.lastSeenAt() == 0 ? one.createdAt() : one.lastSeenAt())
                .reversed())
        .toList();
  }

  /** What the tokens of a session tell of it; null if it is over. */
  private static SessionInfo info(String id, String userId, List<Credential> tokens) {
    long created = timeOf(id);
    long seen = 0;
    long access = 0;
    long refresh = 0;
    Map<String, Object> metadata = Map.of();
    for (Credential one : tokens) {
      created = Math.min(created, one.issuedAt());
      seen = Math.max(seen, one.lastSeenAt());
      if (one.refresh() && one.rotatedAt() != 0) {
        // (it is used up)
        continue;
      }
      if (one.refresh()) {
        refresh = Math.max(refresh, one.expiresAt());
      } else {
        access = Math.max(access, one.expiresAt());
      }
      if (metadata.isEmpty()) {
        metadata = one.metadata();
      }
    }
    // (a session with refresh tokens ends with the last of those)
    long ends = refresh == 0 ? access : refresh;
    return ends == 0
        ? null
        : new SessionInfo(id, userId, kindOf(metadata), created, ends, seen, metadata);
  }

  /** A random id that begins with the time (UUIDv7): the first tokens of a session are gone some day. */
  private static String newId(long now) {
    UUID random = UUID.randomUUID();
    long time = now << 16 | 0x7000 | random.getMostSignificantBits() & 0xfff;
    return new UUID(time, random.getLeastSignificantBits()).toString();
  }

  /** The time an id begins with; without one, later than all others. */
  private static long timeOf(String id) {
    return TIMED.matcher(id).matches()
        ? Long.parseLong(id.substring(0, 8) + id.substring(9, 13), 16)
        : Long.MAX_VALUE;
  }
}
