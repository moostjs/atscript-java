package dev.atscript.auth;

import dev.atscript.AtDef;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Keeps sessions in a table of the app, whose model extends the one of {@code @aooth/auth}:
 *
 * <pre>{@code
 * import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model'
 *
 * @db.table 'sessions'
 * export interface AppSession extends AoothAuthCredential {
 *     @aooth.auth.metadata
 *     @db.json
 *     metadata?: AoothCredentialMetadataBase
 * }
 * }</pre>
 *
 * <p>Without a field that has {@code @aooth.auth.metadata} and {@code @db.json}, nothing is known of the
 * device of a session. Other fields are those of {@link Sessions.Grant#with}.
 *
 * <p>Tokens that have been over for 24 hours are removed, a few with every hundredth new one, but never in
 * a transaction of the app: see {@link #keepOver}.
 */
public final class TableSessions implements SessionStore {
  private static final Set<String> OWN =
      Set.of(
          "token", "userId", "issuedAt", "expiresAt", "kind", "parentCredentialId", "rotatedAt",
          "successor", "sessionId", "lastSeenAt");

  private static final System.Logger LOG = System.getLogger(TableSessions.class.getName());

  /** One new token in so many also removes some that are over, the first one among them. */
  private static final int SWEEP_EVERY = 100;

  /** At most so many at a time, more than are stored between two: nobody waits long for a lock. */
  private static final int SWEEP_LIMIT = 500;

  private final Database database;
  private final Rows<?> rows;
  private final String metadata;
  private final Clock clock;

  /** How long what is over stays, in milliseconds; null for good. Servers whose clocks differ agree by then. */
  private final Long keep;

  private final AtomicLong stored = new AtomicLong();

  public TableSessions(AtType<? extends AtModel> table, Database database) {
    this(table, database, Clock.systemUTC());
  }

  public TableSessions(AtType<? extends AtModel> table, Database database, Clock clock) {
    this.database = database;
    this.rows = Rows.of(table, database);
    this.clock = clock;
    this.keep = Duration.ofDays(1).toMillis();
    AtDef model = table.node().type();
    String name = table.javaType().getSimpleName();
    if (!rows.table().primaryKey().equals(List.of("token")) || !model.propNames().containsAll(OWN)) {
      throw new IllegalArgumentException(name + " does not extend AoothAuthCredential");
    }
    List<String> marked =
        model.propNames().stream()
            .filter(field -> model.prop(field).meta("aooth.auth.metadata") != null)
            .toList();
    if (marked.size() > 1
        || marked.size() == 1
            && (model.prop(marked.get(0)).meta("db.json") == null || OWN.contains(marked.get(0)))) {
      throw new IllegalArgumentException(
          "@aooth.auth.metadata of " + name + " has to be on one field of its own, with @db.json: " + marked);
    }
    this.metadata = marked.isEmpty() ? null : marked.get(0);
  }

  private TableSessions(TableSessions from, Long keep) {
    this.database = from.database;
    this.rows = from.rows;
    this.metadata = from.metadata;
    this.clock = from.clock;
    this.keep = keep;
  }

  /** The same, with tokens that are removed so long after they are over: 24 hours without this. */
  public TableSessions keepOver(Duration time) {
    if (time.isNegative()) {
      throw new IllegalArgumentException("Tokens that are not over would be removed: " + time);
    }
    return new TableSessions(this, time.toMillis());
  }

  /** The same, with tokens that stay when they are over: the app calls {@link #removeOver} itself. */
  public TableSessions keepOverForGood() {
    return new TableSessions(this, null);
  }

  @Override
  public void put(String key, Credential one) {
    rows.insert(row(key, one));
    sweep();
  }

  private void sweep() {
    // (where a transaction of the app is open, a statement that fails could end it, and the sign-in
    // with it: the next new token outside of one makes up for it)
    if (keep == null || database.inTransaction() || stored.getAndIncrement() % SWEEP_EVERY != 0) {
      return;
    }
    try {
      rows.removeMany(over(clock.millis() - keep), Take.first(SWEEP_LIMIT));
    } catch (RuntimeException e) {
      // (the token is stored, and the next time is soon)
      LOG.log(System.Logger.Level.WARNING, "Tokens that are over could not be removed from " + rows.table().name(), e);
    }
  }

  private static Map<String, Object> over(long at) {
    return Map.of("expiresAt", Map.of("$lte", at));
  }

  private Map<String, Object> row(String key, Credential one) {
    Map<String, Object> out = new LinkedHashMap<>(one.data());
    out.put("token", key);
    out.put("userId", one.userId());
    out.put("issuedAt", one.issuedAt());
    out.put("expiresAt", one.expiresAt());
    out.put("kind", one.refresh() ? "refresh" : "access");
    out.put("sessionId", one.sessionId());
    if (one.parent() != null) {
      out.put("parentCredentialId", one.parent());
    }
    if (one.lastSeenAt() != 0) {
      out.put("lastSeenAt", one.lastSeenAt());
    }
    if (!one.metadata().isEmpty()) {
      if (metadata != null) {
        out.put(metadata, one.metadata());
      } else if (Sessions.limits(one.metadata())) {
        throw new IllegalStateException(
            rows.table().name() + " has no field with @aooth.auth.metadata: it cannot keep what limits this token");
      }
    }
    return out;
  }

  @Override
  public Credential get(String key) {
    return rows.first(Map.of("token", key)).map(AtModel::toMap).filter(this::live).map(this::read).orElse(null);
  }

  /** (a token the app has stored with a kind of its own, as for a link in an email, is nobody's session) */
  private boolean live(Map<String, Object> row) {
    Object kind = row.get("kind");
    return (kind == null || kind.equals("access") || kind.equals("refresh"))
        && Values.number(row.get("expiresAt")) > clock.millis();
  }

  private Credential read(Map<String, Object> row) {
    Map<String, Object> data = new LinkedHashMap<>(row);
    data.keySet().removeAll(OWN);
    Map<String, Object> about = metadata == null ? Map.of() : Values.map(data.remove(metadata));
    data.values().removeIf(value -> value == null);
    String userId = (String) row.get("userId");
    Map<String, Object> next = Values.map(row.get("successor"));
    return new Credential(
        userId,
        "refresh".equals(row.get("kind")),
        Values.number(row.get("issuedAt")),
        Values.number(row.get("expiresAt")),
        (String) row.get("sessionId"),
        (String) row.get("parentCredentialId"),
        Values.number(row.get("rotatedAt")),
        next.isEmpty()
            ? null
            : new Tokens(
                userId,
                (String) next.get("accessToken"),
                Values.number(next.get("accessExpiresAt")),
                (String) next.get("refreshToken"),
                Values.number(next.get("refreshExpiresAt"))),
        Values.number(row.get("lastSeenAt")),
        about,
        data);
  }

  @Override
  public boolean rotate(String key, Credential one) {
    Tokens next = one.next();
    return rows.updateMany(
                Map.of("token", key, "rotatedAt", Map.of("$exists", false)),
                Map.of(
                    "rotatedAt", one.rotatedAt(),
                    "successor",
                        Map.of(
                            "accessToken", next.access(),
                            "accessExpiresAt", next.accessExpiresAt(),
                            "refreshToken", next.refresh(),
                            "refreshExpiresAt", next.refreshExpiresAt())))
            .matched()
        > 0;
  }

  @Override
  public void touch(String key, long at) {
    rows.updateMany(Map.of("token", key), Map.of("lastSeenAt", at));
  }

  @Override
  public void remove(String key) {
    rows.removeMany(Map.of("token", key));
  }

  @Override
  public void removeAll(String userId) {
    rows.removeMany(Map.of("userId", userId));
  }

  @Override
  public List<Kept> of(String userId) {
    return rows.find(Map.of("userId", userId)).stream()
        .map(AtModel::toMap)
        .filter(this::live)
        .map(this::kept)
        .toList();
  }

  /** (with what a TypeScript server on the same table keeps for a session that is about to start) */
  @Override
  public List<Kept> toEnd(String userId) {
    return rows.find(Map.of("userId", userId)).stream()
        .map(AtModel::toMap)
        .filter(row -> live(row) || Sessions.RESERVED.equals(row.get("kind")))
        .map(this::kept)
        .toList();
  }

  private Kept kept(Map<String, Object> row) {
    Credential one = read(row);
    return new Kept(
        (String) row.get("token"),
        Sessions.RESERVED.equals(row.get("kind")) ? one.about(Map.of(Sessions.KIND, Sessions.RESERVED)) : one);
  }

  /** Removes all tokens that are over, and gives how many. Needed only with {@link #keepOverForGood}. */
  public long removeOver() {
    return rows.removeMany(over(clock.millis()));
  }
}
