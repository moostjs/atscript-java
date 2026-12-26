package dev.atscript.db;

import dev.atscript.db.WriteLayout.ForeignKey;
import dev.atscript.db.WriteLayout.Reference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Looks after foreign keys where the database does not: rows refer to rows there are, and when a row
 * goes, those that refer to it go as well, or let go of it. Does nothing for other databases.
 */
final class References {
  /** The keys to look for in one question. */
  private static final int MAX_KEYS = 500;

  private static final int MAX_DEPTH = 100;

  private final AtTable table;
  private final RowStore store;
  private final RowWriters writers;

  References(AtTable table, RowStore store, RowWriters writers) {
    this.table = table;
    this.store = store;
    this.writers = writers;
  }

  // ── Rows to be stored ─────────────────────────────────────────────────────

  /**
   * Refuses rows, or patches, that refer to rows there are not. Those of another owner are none,
   * whatever the database itself says about its keys.
   *
   * @param coming tables whose rows may be yet to come
   */
  void check(List<Map<String, Object>> rows, Set<AtTable> coming) {
    for (ForeignKey key : table.writes().foreignKeys) {
      AtTable target = key.type() == null ? null : table.linked(key.type());
      if (target == null || !key.looked() && shared(target) == null) {
        continue;
      }
      if (coming.contains(target)) {
        continue;
      }
      Map<String, List<Object>> wanted = new LinkedHashMap<>();
      for (Map<String, Object> row : rows) {
        List<Object> values = key.fields().stream().map(field -> known(row, field)).toList();
        if (values.stream().noneMatch(java.util.Objects::isNull)) {
          wanted.putIfAbsent(Values.canonical(values), values);
        }
      }
      List<List<Object>> all = List.copyOf(wanted.values());
      for (int from = 0; from < all.size(); from += MAX_KEYS) {
        List<List<Object>> some = all.subList(from, Math.min(all.size(), from + MAX_KEYS));
        if (count(target, any(key.refers(), some)) < some.size()) {
          throw new ConstraintViolation(
              ConstraintViolation.Kind.MISSING_TARGET, null, key.columns(), null, null);
        }
      }
    }
  }

  private Map<String, Object> shared(AtTable target) {
    RowOwner owner = target.owned() ? writers.owner.get() : null;
    return owner == null ? null : owner.shared(target);
  }

  /** How many rows there are of those a key may lead to, for the rows that are written. */
  long count(AtTable target, Map<String, Object> filter) {
    Map<String, Object> shared = shared(target);
    return writers
        .ofAll(target)
        .count(shared == null ? filter : Map.of("$and", List.of(shared, filter)));
  }

  private static Object known(Map<String, Object> row, String field) {
    Object value = value(row, field);
    if (Values.fieldOp(value) != null) {
      throw RequestException.unsupported(
          field,
          "Field operations ($inc/$dec/$mul) are not supported on foreign key \"" + field
              + "\": its reference is checked before the write, which cannot know the result — set the"
              + " value instead");
    }
    return value;
  }

  static Object value(Map<String, Object> row, String field) {
    return row.containsKey(field) ? row.get(field) : Values.at(row, field);
  }

  /** The filter for the rows with any of the values. */
  static Map<String, Object> any(List<String> fields, List<List<Object>> values) {
    if (fields.size() == 1) {
      List<Object> of = new ArrayList<>();
      values.forEach(value -> of.add(value.get(0)));
      return Map.of(fields.get(0), of.size() == 1 ? of.get(0) : Map.of("$in", of));
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (List<Object> value : values) {
      Map<String, Object> one = new LinkedHashMap<>();
      for (int i = 0; i < fields.size(); i++) {
        one.put(fields.get(i), value.get(i));
      }
      out.add(one);
    }
    return out.size() == 1 ? out.get(0) : Map.of("$or", out);
  }

  // ── Rows to go ────────────────────────────────────────────────────────────

  /** Removes the rows of a filter, or one of them, and sees to those that refer to them. */
  long remove(Map<String, Object> filter, boolean one) {
    if (table.writes().references.isEmpty()) {
      return one ? store.remove(filter) : store.removeAll(filter);
    }
    return writers.database.transaction(() -> remove(filter, new HashSet<>(), 1));
  }

  /** {@code going}: the rows on their way out already, which are not to be asked about again. */
  private long remove(Map<String, Object> filter, Set<String> going, int depth) {
    if (depth > MAX_DEPTH) {
      throw new IllegalStateException(
          "Cascade delete aborted: chain exceeded " + MAX_DEPTH
              + " levels, likely caused by a circular or deeply nested cascade relationship");
    }
    List<Reference> references = table.writes().references;
    Set<String> fields = new LinkedHashSet<>(table.primaryKey());
    references.forEach(reference -> fields.addAll(reference.to()));
    List<String> names = List.copyOf(fields);
    List<AtColumn> columns = table.columns(names);
    List<Map<String, Object>> rows = new ArrayList<>();
    List<String> added = new ArrayList<>();
    for (Object[] cells : references.isEmpty() ? List.<Object[]>of() : store.find(columns, filter, false, true)) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (int i = 0; i < cells.length; i++) {
        row.put(names.get(i), store.value(columns.get(i), cells[i]));
      }
      List<Object> key = new ArrayList<>();
      table.primaryKey().forEach(name -> key.add(row.get(name)));
      String text = table.name() + " " + Values.canonical(key);
      if (going.add(text)) {
        added.add(text);
        rows.add(row);
      }
    }
    if (!rows.isEmpty()) {
      for (Reference reference : references) {
        refuse(reference, rows);
      }
      for (Reference reference : references) {
        follow(reference, rows, going, depth);
      }
    }
    added.forEach(going::remove);
    // (what a condition on related rows says may have changed with them)
    if (!table.primaryKey().isEmpty() && !references.isEmpty()) {
      return rows.isEmpty() ? 0 : store.removeAll(any(table.primaryKey(), keys(rows)));
    }
    return store.removeAll(filter);
  }

  private List<List<Object>> keys(List<Map<String, Object>> rows) {
    return rows.stream()
        .map(row -> table.primaryKey().stream().map(row::get).toList())
        .toList();
  }

  private static Map<String, Object> children(
      Reference reference, List<Map<String, Object>> rows) {
    List<List<Object>> values = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      List<Object> value = new ArrayList<>();
      reference.to().forEach(field -> value.add(row.get(field)));
      if (!value.contains(null)) {
        values.add(value);
      }
    }
    return values.isEmpty() ? null : any(reference.fields(), values);
  }

  /** Before anything is changed: rows that others hold on to stay. */
  private void refuse(Reference reference, List<Map<String, Object>> rows) {
    if (!holds(reference, rows)) {
      return;
    }
    Map<String, Object> children = children(reference, rows);
    RowWriter writer = writers.ofAll(table.linked(reference.table()));
    long count = children == null ? 0 : writer.store().count(children);
    boolean checked = table.dialect().checksKeys();
    if (count > 0 && (checked || reference.onDelete().equals("setDefault"))) {
      // (one that goes for another reason does not hold on)
      List<Map<String, Object>> gone =
          table.writes().references.stream()
              .filter(r -> r.table() == reference.table() && r.onDelete().equals("cascade"))
              .map(r -> children(r, rows))
              .filter(java.util.Objects::nonNull)
              .collect(Collectors.toCollection(ArrayList::new));
      if (checked && reference.table() == table.type() && !table.primaryKey().isEmpty()) {
        gone.add(any(table.primaryKey(), keys(rows)));
      }
      if (!gone.isEmpty()) {
        count -= writer.store().count(Map.of("$and", List.of(children, Map.of("$or", gone))));
      }
    }
    if (count > 0) {
      // (told here: in a cascade the table is not the one the request is about)
      throw RequestException.conflict(
          "CONFLICT",
          List.of(
              WriteErrors.referenced(
                  table,
                  "delete from",
                  writer.table().name(),
                  count + " record(s)",
                  reference.fields())));
    }
  }

  private static boolean holds(Reference reference, List<Map<String, Object>> rows) {
    if (!reference.onDelete().equals("setDefault")) {
      return reference.onDelete().equals("restrict");
    }
    return rows.stream()
        .anyMatch(
            row -> {
              for (int i = 0; i < reference.fields().size(); i++) {
                Object value = reference.defaults().get(reference.fields().get(i));
                if (value == null || !Values.same(value, row.get(reference.to().get(i)))) {
                  return false;
                }
              }
              return true;
            });
  }

  private void follow(
      Reference reference, List<Map<String, Object>> rows, Set<String> going, int depth) {
    Map<String, Object> children = children(reference, rows);
    if (children == null || reference.onDelete().equals("restrict")) {
      return;
    }
    RowWriter writer = writers.ofAll(table.linked(reference.table()));
    switch (reference.onDelete()) {
      case "cascade" ->
          writer.errors.removing(() -> writer.references().remove(children, going, depth + 1));
      case "setNull" -> {
        Map<String, Object> none = new LinkedHashMap<>();
        reference.fields().forEach(field -> none.put(field, null));
        change(writer, none, children);
      }
      default -> change(writer, reference.defaults(), children);
    }
  }

  private void change(RowWriter writer, Map<String, Object> values, Map<String, Object> children) {
    writer.errors.writing(
        () -> {
          writer.changeAll(values, children, writers.clock.millis());
          return null;
        });
  }
}
