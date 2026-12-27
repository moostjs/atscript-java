package dev.atscript.db;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The rows of a table for the application itself:
 *
 * <pre>{@code
 * Rows<Order> orders = Rows.of(Order.TYPE, database);
 *
 * List<Order> late = orders.find(Map.of("status", "open", "dueAt", Map.of("$lt", now)));
 * orders.updateMany(Map.of("status", "open"), Map.of("status", "late"));
 * }</pre>
 *
 * <p>Filters, new rows and patches are maps by the names of the model. Their values are those of the
 * records ({@code BigDecimal}, constants of enums, other records) or what clients send. They are
 * checked as those of clients are, and defaults, versions and related rows are looked after. But no
 * {@link ReadRules} or {@link WriteRules} are asked: the application sees and may write everything.
 *
 * <p>Each call is stored as a whole or not at all; {@link Database#transaction} puts several together.
 * May be shared between threads.
 */
public final class Rows<T extends AtModel> {
  /**
   * What became of the rows of a write.
   *
   * @param matched how many there were
   * @param modified how many of them were changed; some databases do not count those that had the new
   *     values already
   */
  public record Changed(long matched, long modified) {}

  private final AtType<T> type;
  private final AtTable table;
  private final Database database;
  private final Clock clock;
  private final RelationReader relations;
  private final RowSource source;

  /** Null for a view. */
  private final TableWriter requests;

  private final RowWriter writer;

  /** The condition the rows meet that there are, or null. */
  private final Map<String, Object> scope;

  private final WriteRules writes;

  /** Those for the rows of relations. */
  private final ReadRules related;

  private Rows(AtType<T> type, Database database, Clock clock, Supplier<String> uuids) {
    this.type = type;
    this.table = AtTable.of(type.node());
    this.database = database;
    this.clock = clock;
    this.relations = new RelationReader(database);
    this.source = relations.source(table);
    this.writer = table.view() ? null : new RowWriters(database, clock, uuids, true).of(table);
    this.requests = table.view() ? null : TableWriter.own(table, database, clock, uuids);
    this.scope = null;
    this.writes = WriteRules.ALL;
    this.related = ReadRules.ALL;
  }

  private Rows(
      Rows<T> all, Map<String, Object> scope, WriteRules writes, ReadRules related) {
    this.type = all.type;
    this.table = all.table;
    this.database = all.database;
    this.clock = all.clock;
    this.relations = all.relations;
    this.source = all.source;
    this.writer = all.writer;
    this.requests = all.requests;
    this.scope = scope;
    this.writes = writes;
    this.related = related == ReadRules.ALL ? related : new WholeRows(related);
  }

  /** Which rows of relations there are, with all their fields. */
  private record WholeRows(ReadRules rules) implements ReadRules {
    @Override
    public Map<String, Object> scope() {
      return rules.scope();
    }

    @Override
    public Map<String, Object> scope(String relation) {
      return rules.scope(relation);
    }

    @Override
    public ReadRules related(String relation) {
      return new WholeRows(rules.related(relation));
    }
  }

  /**
   * @throws IllegalArgumentException for a model that is no table or view, or sealed fields without a
   *     key
   * @throws RequestException {@code OWNER_INVALID} for a database of an owner that is named by other
   *     fields than those of the table
   */
  public static <T extends AtModel> Rows<T> of(AtType<T> type, Database database) {
    RowOwner.check(AtTable.of(type.node()), database);
    return new Rows<>(type, database, Clock.systemUTC(), () -> UUID.randomUUID().toString());
  }

  public AtTable table() {
    return table;
  }

  /**
   * The same rows for work on behalf of someone who may not see or change them all. Rows outside {@code
   * scope} do not exist, and {@code writes} are asked as for a request of a client, so that what is
   * refused there is refused here. Which fields there are is not limited: the application is to know
   * what it names.
   *
   * <p>{@link #updateMany} finds the rows first and changes them by their keys.
   *
   * @param scope a filter, or null for all rows
   * @param related says which rows of relations there are
   */
  public Rows<T> within(Map<String, Object> scope, WriteRules writes, ReadRules related) {
    if (this.scope != null
        || this.writes != WriteRules.ALL
        || this.related != ReadRules.ALL) {
      throw new IllegalStateException("These rows are limited already");
    }
    return new Rows<>(this, scope, writes, related);
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  /** The rows that meet a filter, {@code Map.of()} for all. */
  public List<T> find(Map<String, Object> filter) {
    return find(filter, Take.ALL);
  }

  public List<T> find(Map<String, Object> filter, Take take) {
    List<AtColumn> shown = new ArrayList<>();
    for (AtColumn column : table.columns().values()) {
      if (column.computed()) {
        throw new UnsupportedOperationException(
            column.path() + " of " + table.name() + " is computed by its controller");
      }
      shown.add(column);
    }
    List<RelationReader.Load> with = related(take);
    RowSource.Found found =
        source.find(
            shown, RelationReader.keys(table, with), where(filter), order(take), take.limit,
            take.skip);
    relations.load(found, with);
    return found.rows().stream().map(type::bind).toList();
  }

  private List<RelationReader.Load> related(Take take) {
    if (take.with.isEmpty()) {
      return List.of();
    }
    List<With> with =
        With.of(
            take.with.stream()
                .map(name -> Map.of("name", name, "filter", Map.of(), "controls", Map.of()))
                .toList());
    RelationReader.checkNames(table, with, related);
    return relations.whole(table, with, related);
  }

  /** The first row that meets a filter: {@code Map.of("id", 7)}. */
  public Optional<T> first(Map<String, Object> filter) {
    return find(filter, Take.first(1)).stream().findFirst();
  }

  public long count(Map<String, Object> filter) {
    return source.count(where(filter));
  }

  /**
   * The filter for rows by a text that is to be the value of a field, as an id from a URL or a token:
   * {@code "7"} for a number 7. Empty where it can be no value of that field, so that no row has it.
   */
  public Optional<Map<String, Object>> filterOf(String field, String text) {
    if (!table.columns().containsKey(field)) {
      throw RequestException.unknownField(field);
    }
    return new RowKeys(table).key(List.of(field), Map.of(field, text)).stream().findFirst();
  }

  private Condition where(Map<String, Object> given) {
    Map<String, Object> filter = JavaValues.filter(table, given);
    table.gate().own(filter);
    Condition asked = filter.isEmpty() ? Condition.ALL : source.where(filter, ReadRules.ALL, null);
    return scope == null ? asked : source.within(scope).and(asked);
  }

  /** What the writes for clients ask, too. */
  private ReadRules reads() {
    return scope == null
        ? ReadRules.ALL
        : new ReadRules() {
          @Override
          public Map<String, Object> scope() {
            return scope;
          }

          @Override
          public ReadRules related(String relation) {
            return ALL;
          }
        };
  }

  private List<Sorting.Key> order(Take take) {
    for (String field : take.sort.keySet()) {
      if (!table.columns().containsKey(field)) {
        throw RequestException.unknownField(field);
      }
    }
    return take == Take.ALL
        ? List.of()
        : source.sorting.pageOrder(Map.of("$sort", take.sort));
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  /**
   * Stores a new row and gives its id: the value of the primary key, a map for one of several fields,
   * or null without one. What the row leaves out gets its default.
   */
  public Object insert(Map<String, Object> row) {
    return requests().insert(JavaValues.row(table, row), null, reads(), writes).get("insertedId");
  }

  /** Stores new rows and gives their ids. */
  public List<?> insertMany(List<Map<String, Object>> rows) {
    return rows.isEmpty()
        ? List.of()
        : (List<?>)
            requests().insert(plain(rows), null, reads(), writes).get("insertedIds");
  }

  /**
   * Puts a row in place of the stored one with its primary key. With a {@code @db.column.version}
   * field the stored one must have the same version still.
   *
   * @throws RequestException with status 409 when it has another version
   */
  public Changed replace(T row) {
    return changed(requests().replace(row.toMap(), reads(), writes));
  }

  /** Changes some fields of the row the patch names by its key: {@code {"id": 7, "status": "late"}}. */
  public Changed update(Map<String, Object> patch) {
    return changed(requests().update(JavaValues.row(table, patch), reads(), writes));
  }

  /** Applies a patch to all rows that meet a filter; operators count for each row by itself. */
  public Changed updateMany(Map<String, Object> filter, Map<String, Object> patch) {
    return updateMany(filter, patch, Take.ALL);
  }

  /**
   * Applies a patch to some rows of a filter at a time. A loop until none is matched ends when the
   * patch takes the rows out of the filter:
   *
   * <pre>{@code
   * while (orders.updateMany(open, archived, Take.first(500)).matched() > 0) {}
   * }</pre>
   */
  public Changed updateMany(Map<String, Object> filter, Map<String, Object> patch, Take take) {
    requests().insertOnly(InsertOnly.Write.UPDATE);
    if (writes != WriteRules.ALL) {
      return database.transaction(() -> updateEach(filter, patch, take));
    }
    RowWriter.Some some = some(filter, take);
    Level level = new Level(ReadRules.ALL, 0, clock.millis());
    RowWriter.Item item = writer.prepareMany(Values.object(Values.copy(JavaValues.row(table, patch))), level);
    boolean picks = writer.picks(item, some);
    if (picks) {
      requireKey();
    }
    boolean together = picks || writer.limits(item);
    Supplier<RowStore.Applied> write =
        () -> writer.updateMany(together ? item.copy() : item, some, level);
    RowStore.Applied out = together ? database.transaction(write) : write.get();
    return new Changed(out.count(), out.modified());
  }

  private Changed updateEach(Map<String, Object> filter, Map<String, Object> patch, Take take) {
    requireKey();
    some(filter, take);
    for (String field : table.primaryKey()) {
      if (patch.containsKey(field)) {
        throw RequestException.invalidQuery(field, "A patch of many rows cannot name their key");
      }
    }
    List<Map<String, Object>> patches =
        source
            .find(
                table.columns(table.primaryKey()), List.of(), where(filter), order(take), take.limit,
                null)
            .rows()
            .stream()
            .map(
                key -> {
                  Map<String, Object> one = new LinkedHashMap<>(patch);
                  one.putAll(key);
                  return one;
                })
            .toList();
    return patches.isEmpty()
        ? new Changed(0, 0)
        : changed(requests().update(plain(patches), reads(), writes));
  }

  /** Removes all rows that meet a filter, and gives how many. */
  public long removeMany(Map<String, Object> filter) {
    return removeMany(filter, Take.ALL);
  }

  /** Removes some rows of a filter at a time: 0 says that none is left. */
  public long removeMany(Map<String, Object> filter, Take take) {
    requests().insertOnly(InsertOnly.Write.REMOVE_MANY);
    writes.allow(WriteAction.REMOVE);
    RowWriter.Some some = some(filter, take);
    return some.limit() == null
        ? writer.removeMany(some)
        : database.transaction(() -> writer.removeMany(some));
  }

  /**
   * Counts the versions of rows up without changing them, so that whoever read them before cannot
   * write them any more. Each key has the primary key and the version it is expected to have.
   *
   * @throws RequestException with status 409 when a row is gone or has another version: then none is
   *     touched
   */
  public Changed touch(List<Map<String, Object>> keys) {
    return touch(keys, true);
  }

  /** As {@link #touch}, but leaves out rows that are gone or have another version. */
  public Changed touchAny(List<Map<String, Object>> keys) {
    return touch(keys, false);
  }

  private Changed touch(List<Map<String, Object>> keys, boolean all) {
    requests().insertOnly(InsertOnly.Write.UPDATE);
    if (scope != null || writes != WriteRules.ALL) {
      throw new UnsupportedOperationException("Rows within a scope cannot be touched");
    }
    if (writer.version() == null) {
      throw new UnsupportedOperationException(table.name() + " has no @db.column.version");
    }
    String version = writer.version().path();
    // (a key they are a part of is whole without them)
    Map<String, Object> held = RowOwner.held(table, OwnedDatabase.owner(database));
    List<Map<String, Object>> filters = new ArrayList<>();
    Set<String> known = new HashSet<>();
    for (int i = 0; i < keys.size(); i++) {
      Map<String, Object> key = JavaValues.row(table, keys.get(i));
      String at = "[" + i + "]";
      Map<String, Object> filter = new LinkedHashMap<>();
      for (String field : table.primaryKey()) {
        Object value = key.get(field) == null ? held.get(field) : key.get(field);
        if (value == null) {
          throw RequestException.invalidQuery(
              at + "." + field, "touchMany: each key must carry its \"" + field + "\"");
        }
        filter.put(field, value);
      }
      for (String field : key.keySet()) {
        if (!filter.containsKey(field) && !field.equals(version)) {
          throw RequestException.invalidQuery(
              at + "." + field, "touchMany: a touch carries no payload");
        }
      }
      if (!known.add(Values.canonical(filter))) {
        throw RequestException.invalidQuery(at, "touchMany: duplicate key " + filter);
      }
      if (!(key.get(version) instanceof Number expected)) {
        throw RequestException.invalidQuery(
            at + "." + version,
            "touchMany: each key must carry its expected \"" + version + "\" (number)");
      }
      filter.put(version, RowWriter.integer(expected, version, at + "."));
      table.gate().values(filter);
      filters.add(filter);
    }
    if (filters.isEmpty()) {
      return new Changed(0, 0);
    }
    Level level = new Level(ReadRules.ALL, 0, clock.millis());
    RowStore.Applied out = database.transaction(() -> writer.touch(filters, all, level));
    return new Changed(out.count(), out.modified());
  }

  // ── Parts ─────────────────────────────────────────────────────────────────

  private TableWriter requests() {
    if (requests == null) {
      throw new UnsupportedOperationException(
          table.name() + " is a view: its rows cannot be written");
    }
    return requests;
  }

  private List<Map<String, Object>> plain(List<Map<String, Object>> rows) {
    return rows.stream().map(row -> JavaValues.row(table, row)).toList();
  }

  private RowWriter.Some some(Map<String, Object> given, Take take) {
    Map<String, Object> filter = JavaValues.filter(table, given);
    if (!take.with.isEmpty()) {
      throw new IllegalArgumentException("A write loads no related rows");
    }
    if (take.skip != null) {
      throw new IllegalArgumentException("A write cannot skip rows");
    }
    if (take.limit == null && !take.sort.isEmpty()) {
      throw new IllegalArgumentException("An order says which rows go first: it needs a limit");
    }
    if (take.limit != null) {
      requireKey();
    }
    table.gate().own(filter);
    return new RowWriter.Some(
        scope == null ? filter : Map.of("$and", List.of(table.gate().scope(scope), filter)),
        order(take),
        take.limit);
  }

  private void requireKey() {
    if (table.primaryKey().isEmpty()) {
      throw new UnsupportedOperationException(
          table.name() + " has no primary key: its rows cannot be picked one by one");
    }
  }

  private static Changed changed(Map<String, Object> counts) {
    return new Changed(
        ((Number) counts.get("matchedCount")).longValue(),
        ((Number) counts.get("modifiedCount")).longValue());
  }
}
