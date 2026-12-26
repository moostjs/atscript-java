package dev.atscript.arbac;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.RowOwner;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * The users of the application in a table of its own, with their roles where the model says:
 *
 * <pre>{@code
 * @db.table 'staff'
 * export interface Staff {
 *     @meta.id
 *     id: number.int
 *     @arbac.userId
 *     @db.index.unique
 *     email: string
 *     @arbac.role
 *     roles: string[]
 *     team: string
 * }
 * }</pre>
 *
 * <p>Users are found by the field with {@code @arbac.userId}, else by the preferred id of the table,
 * else by its primary key. {@code @arbac.role} is on a text, on a list of texts, or on a {@code
 * @db.rel.from} relation to a table with a row for each role a user has; the name of the role is the
 * id of that row, found in the same way. What the roles may ask about a user is the whole row.
 *
 * <p>May be shared between threads.
 *
 * @param <T> the model of the users
 */
public final class UserTable<T extends AtModel> {
  private static final int MOST = 1000;

  /** {@code id}: as the row has it, which the database may find by another text too. */
  private record Kept<T>(Subject<T> user, String id, long since) {}

  private record Read<T>(Subject<T> user, String id) {}

  private final Rows<T> rows;
  private final String id;

  /** Null when the model says nothing of roles: then nobody has one. */
  private final String role;

  /** The field of the related rows that names a role; null when the roles are in the row itself. */
  private final String named;

  /** Whether the users are those of an owner that may be another one with each request. */
  private final boolean owners;

  /** How long users are kept, or null. */
  private final Duration time;

  private final Map<String, Kept<T>> kept = new ConcurrentHashMap<>();
  private final AtomicLong changes = new AtomicLong();

  /**
   * @throws IllegalArgumentException for a model whose annotations do not say which field is the id, or
   *     say it of the roles twice
   */
  public UserTable(AtType<T> type, Database database) {
    this.rows = Rows.of(type, database);
    this.time = null;
    AtTable table = rows.table();
    this.id = identifier(table);
    List<String> roles = annotated(table, "arbac.role");
    if (roles.size() > 1) {
      throw new IllegalArgumentException(
          table.type().id() + " has @arbac.role on several fields: " + String.join(", ", roles));
    }
    this.role = roles.isEmpty() ? null : roles.get(0);
    AtTable.Relation relation = role == null ? null : table.relation(role);
    if (relation != null && !relation.direction().equals("from")) {
      throw new IllegalArgumentException(
          "@arbac.role on the relation \"" + role + "\" of " + table.type().id()
              + ": it has to be a @db.rel.from");
    }
    this.named = relation == null ? null : identifier(table.related(relation));
    this.owners = RowOwner.changes(database) && (table.owned() || relation != null && table.related(relation).owned());
  }

  private UserTable(UserTable<T> from, Duration time) {
    this.rows = from.rows;
    this.id = from.id;
    this.role = from.role;
    this.named = from.named;
    this.owners = from.owners;
    this.time = time;
  }

  private static List<String> annotated(AtTable table, String annotation) {
    return table.type().type().propNames().stream()
        .filter(name -> table.type().prop(name).meta(annotation) != null)
        .toList();
  }

  private static String identifier(AtTable table) {
    List<String> said = annotated(table, "arbac.userId");
    for (List<String> fields : List.of(said, table.preferredId(), table.primaryKey())) {
      if (fields.size() == 1) {
        return fields.get(0);
      }
      if (fields == said && !said.isEmpty()) {
        break;
      }
    }
    throw new IllegalArgumentException(
        table.type().id() + " needs one field that identifies its rows: annotate it with"
            + " @arbac.userId");
  }

  /**
   * The same table, keeping users and their roles for some time, up to a thousand of them. A change
   * counts when that has passed, or at once here after {@link #changed}; not at once in other
   * processes.
   */
  public UserTable<T> keeping(Duration time) {
    if (time.isNegative() || time.isZero()) {
      throw new IllegalArgumentException("Users cannot be kept for " + time);
    }
    if (owners) {
      throw new IllegalArgumentException(
          "Users cannot be kept where each request has those of another owner");
    }
    return new UserTable<>(this, time);
  }

  /** To be called when a user or their roles were changed. */
  public void changed(String id) {
    changes.incrementAndGet();
    kept.entrySet()
        .removeIf(one -> one.getKey().equalsIgnoreCase(id) || one.getValue().id.equalsIgnoreCase(id));
  }

  /** {@link #changed(String)}, for any of them. */
  public void changed() {
    changes.incrementAndGet();
    kept.clear();
  }

  /** The user with an id. One there is not has no roles, so that nothing is allowed. */
  public Subject<T> find(String id) {
    if (time == null) {
      return read(id).map(Read::user).orElseGet(() -> nobody(id));
    }
    long now = System.nanoTime();
    Kept<T> known = kept.get(id);
    if (known != null && now - known.since < time.toNanos()) {
      return known.user;
    }
    long before = changes.get();
    Optional<Read<T>> user = read(id);
    if (user.isEmpty()) {
      kept.remove(id);
      return nobody(id);
    }
    if (kept.size() >= MOST) {
      drop(now);
    }
    Kept<T> fresh = new Kept<>(user.get().user, user.get().id, now);
    kept.put(id, fresh);
    if (changes.get() != before) {
      // (what was read may be older than the change)
      kept.remove(id, fresh);
    }
    return user.get().user;
  }

  private void drop(long now) {
    kept.values().removeIf(one -> now - one.since >= time.toNanos());
    if (kept.size() >= MOST) {
      kept.entrySet().stream()
          .min(java.util.Comparator.comparingLong(one -> one.getValue().since - now))
          .ifPresent(oldest -> kept.remove(oldest.getKey(), oldest.getValue()));
    }
  }

  private Subject<T> nobody(String id) {
    return new Subject<>(
        id,
        List.of(),
        () -> {
          throw new IllegalStateException("There is no user " + id);
        });
  }

  private Optional<Read<T>> read(String id) {
    // (a second one would be somebody else)
    Take some = Take.first(2);
    List<T> found =
        rows.filterOf(this.id, id)
            .map(filter -> rows.find(filter, named == null ? some : some.with(role)))
            .orElse(List.of());
    if (found.size() > 1) {
      throw new IllegalStateException(
          "Several rows of " + rows.table().type().id() + " have the " + this.id + " of one user: "
              + id);
    }
    return found.stream()
        .findFirst()
        .map(
            row ->
                new Read<>(
                    new Subject<>(id, role == null ? List.of() : roles(row), () -> row),
                    String.valueOf(row.toMap().get(this.id))));
  }

  private List<String> roles(T row) {
    Object given = row.toMap().get(role);
    List<Object> all = new ArrayList<>();
    if (given instanceof List<?> several) {
      all.addAll(several);
    } else {
      all.add(given);
    }
    Set<String> out = new LinkedHashSet<>();
    for (Object one : all) {
      Object name = named != null && one instanceof Map<?, ?> granted ? granted.get(named) : one;
      if (name instanceof String text && !text.isEmpty()) {
        out.add(text);
      }
    }
    return List.copyOf(out);
  }
}
