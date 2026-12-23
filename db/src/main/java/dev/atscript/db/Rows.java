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
 * <p>Filters, new rows and patches are what clients send: plain values by the names of the model. They
 * are checked in the same way, and defaults, versions and related rows are looked after. But no {@link
 * ReadRules} or {@link WriteRules} are asked: the application sees and may write everything.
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
  private final RowSource source;

  /** Null for a view. */
  private final TableWriter requests;

  private final RowWriter writer;

  private Rows(AtType<T> type, Database database, Clock clock, Supplier<String> uuids) {
    this.type = type;
    this.table = AtTable.of(type.node());
    this.database = database;
    this.clock = clock;
    this.source = RowSource.of(table, database);
    this.writer = table.view() ? null : new RowWriters(database, clock, uuids).of(table);
    this.requests = table.view() ? null : new TableWriter(table, database, clock, uuids);
  }

  /**
   * @throws IllegalArgumentException for a model that is no table or view, or sealed fields without a
   *     key
   */
  public static <T extends AtModel> Rows<T> of(AtType<T> type, Database database) {
    return new Rows<>(type, database, Clock.systemUTC(), () -> UUID.randomUUID().toString());
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  /** The rows that meet a filter, {@code Map.of()} for all. Related rows are not loaded. */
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
    return source
        .find(shown, List.of(), where(filter), order(take), take.limit, take.skip)
        .rows()
        .stream()
        .map(type::bind)
        .toList();
  }

  /** The first row that meets a filter: {@code Map.of("id", 7)}. */
  public Optional<T> first(Map<String, Object> filter) {
    return find(filter, Take.first(1)).stream().findFirst();
  }

  public long count(Map<String, Object> filter) {
    return source.count(where(filter));
  }

  private Condition where(Map<String, Object> filter) {
    table.gate().own(filter);
    return filter.isEmpty() ? Condition.ALL : source.where(filter, ReadRules.ALL, null);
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
    return requests().insert(row, null, ReadRules.ALL, WriteRules.ALL).get("insertedId");
  }

  /** Stores new rows and gives their ids. */
  public List<?> insertMany(List<Map<String, Object>> rows) {
    return rows.isEmpty()
        ? List.of()
        : (List<?>)
            requests().insert(rows, null, ReadRules.ALL, WriteRules.ALL).get("insertedIds");
  }

  /**
   * Puts a row in place of the stored one with its primary key. With a {@code @db.column.version}
   * field the stored one must have the same version still.
   *
   * @throws RequestException with status 409 when it has another version
   */
  public Changed replace(T row) {
    return changed(requests().replace(row.toMap(), ReadRules.ALL, WriteRules.ALL));
  }

  /** Changes some fields of the row the patch names by its key: {@code {"id": 7, "status": "late"}}. */
  public Changed update(Map<String, Object> patch) {
    return changed(requests().update(patch, ReadRules.ALL, WriteRules.ALL));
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
    requests();
    RowWriter.Some some = some(filter, take);
    Level level = new Level(ReadRules.ALL, 0, clock.millis());
    RowWriter.Item item = writer.prepareMany(Values.object(Values.copy(patch)), level);
    boolean picks = writer.picks(item, some);
    if (picks) {
      requireKey();
    }
    Supplier<RowStore.Applied> write =
        () -> writer.updateMany(picks ? item.copy() : item, some, level);
    RowStore.Applied out = picks ? database.transaction(write) : write.get();
    return new Changed(out.count(), out.modified());
  }

  /** Removes all rows that meet a filter, and gives how many. */
  public long removeMany(Map<String, Object> filter) {
    return removeMany(filter, Take.ALL);
  }

  /** Removes some rows of a filter at a time: 0 says that none is left. */
  public long removeMany(Map<String, Object> filter, Take take) {
    requests();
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
    requests();
    if (writer.version() == null) {
      throw new UnsupportedOperationException(table.name() + " has no @db.column.version");
    }
    String version = writer.version().path();
    List<Map<String, Object>> filters = new ArrayList<>();
    Set<String> known = new HashSet<>();
    for (int i = 0; i < keys.size(); i++) {
      Map<String, Object> key = keys.get(i);
      String at = "[" + i + "]";
      Map<String, Object> filter = new LinkedHashMap<>();
      for (String field : table.primaryKey()) {
        if (key.get(field) == null) {
          throw RequestException.invalidQuery(
              at + "." + field, "touchMany: each key must carry its \"" + field + "\"");
        }
        filter.put(field, key.get(field));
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

  private RowWriter.Some some(Map<String, Object> filter, Take take) {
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
    return new RowWriter.Some(filter, order(take), take.limit);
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
