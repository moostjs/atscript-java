package dev.atscript.db;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Stores and changes the rows of an owner only. Every write of a table with an owner goes through
 * here: a filter gets the owner added, a new row must hold it, and a change must not name it.
 */
final class OwnedStore extends RowStore {
  private final RowStore store;
  private final Supplier<RowOwner> owner;

  OwnedStore(RowStore store, Supplier<RowOwner> owner) {
    super(store.table);
    this.store = store;
    this.owner = owner;
  }

  private Map<String, Object> held() {
    return RowOwner.held(table, owner);
  }

  private Map<String, Object> own(Map<String, Object> filter) {
    Map<String, Object> held = held();
    return held.isEmpty()
        ? filter
        : filter.isEmpty() ? held : Map.of("$and", List.of(held, filter));
  }

  /**
   * The condition for one row. One found by its key is changed only if it is the owner's, which the
   * statement itself says: there is no other to choose.
   */
  private Map<String, Object> ownRow(Map<String, Object> filter) {
    Map<String, Object> held = held();
    if (held.isEmpty()
        || held.entrySet().stream()
            .allMatch(one -> Values.same(filter.get(one.getKey()), one.getValue()))) {
      // (a key that has the owner in it says it already)
      return filter;
    }
    if (held.keySet().stream().anyMatch(filter::containsKey)) {
      return own(filter);
    }
    for (String name : filter.keySet()) {
      if (name.startsWith("$")) {
        return own(filter);
      }
    }
    Map<String, Object> out = new LinkedHashMap<>(filter);
    out.putAll(held);
    return out;
  }

  private void hold(Map<String, Object> row, Set<String> left) {
    held()
        .forEach(
            (path, value) -> {
              if (!Values.same(row.get(path), value)
                  && !(left.contains(path) && !row.containsKey(path))) {
                throw RequestException.otherOwner("", path);
              }
            });
  }

  @Override
  boolean repeats() {
    return store.repeats();
  }

  @Override
  void checkValues(List<Map<String, Object>> rows) {
    store.checkValues(rows);
  }

  @Override
  List<Object> insert(List<Map<String, Object>> rows, boolean ignore) {
    rows.forEach(row -> hold(row, Set.of()));
    return store.insert(rows, ignore);
  }

  @Override
  Change replace(Map<String, Object> row, Set<String> left) {
    hold(row, left);
    return store.replace(row, left);
  }

  @Override
  Change patch(RowPatch patch, Map<String, List<Object>> arrays) {
    for (String path : held().keySet()) {
      if (patch.values.containsKey(path) || patch.ops.containsKey(path)) {
        throw RequestException.otherOwner("", path);
      }
    }
    return store.patch(patch, arrays);
  }

  @Override
  Applied apply(
      Change change, Map<String, Object> filter, AtColumn version, Object expected,
      boolean returnKeys) {
    return store.apply(change, ownRow(filter), version, expected, returnKeys);
  }

  @Override
  Applied applyAll(Change change, Map<String, Object> filter) {
    return store.applyAll(change, own(filter));
  }

  @Override
  List<Object[]> pick(Map<String, Object> filter, List<Sorting.Key> order, Long limit) {
    return store.pick(own(filter), order, limit);
  }

  @Override
  long remove(Map<String, Object> filter) {
    return store.remove(ownRow(filter));
  }

  @Override
  long removeAll(Map<String, Object> filter) {
    return store.removeAll(own(filter));
  }

  @Override
  long count(Map<String, Object> filter) {
    return store.count(own(filter));
  }

  @Override
  List<Object[]> find(
      List<AtColumn> columns, Map<String, Object> filter, boolean one, boolean locked) {
    return store.find(columns, own(filter), one, locked);
  }

  @Override
  Object value(AtColumn column, Object cell) {
    return store.value(column, cell);
  }
}
