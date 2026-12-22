package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Applies {@code $remove}, {@code $update}, {@code $upsert} and {@code $insert} to a stored list. */
final class ArrayPatch {
  private final AtColumn column;
  private final boolean merge;
  private final List<String> keys;
  private final Set<String> secrets;

  ArrayPatch(AtColumn column, boolean merge) {
    this.column = column;
    this.merge = merge;
    this.keys = TypeShape.itemKeys(column.type());
    this.secrets = TypeShape.writeOnly(column.type().type().of());
  }

  /** The list to store in place of {@code stored}; null for one that stays null. */
  List<Object> apply(Object stored, Map<String, Object> ops) {
    if (stored != null && !(stored instanceof List)) {
      throw new IllegalStateException(
          "Cannot apply array patch operators to \"" + column.name()
              + "\": its stored value is not an array");
    }
    List<Object> remove = items(ops, "$remove");
    List<Object> update = keys.isEmpty() ? List.of() : items(ops, "$update");
    List<Object> upsert = items(ops, "$upsert");
    List<Object> insert = items(ops, "$insert");
    if (stored == null
        && remove.isEmpty() && update.isEmpty() && upsert.isEmpty() && insert.isEmpty()) {
      return null;
    }
    List<Object> out = stored == null ? new ArrayList<>() : new ArrayList<>((List<?>) stored);
    if (keys.isEmpty()) {
      Set<String> removed = new HashSet<>();
      remove.forEach(item -> removed.add(Values.canonical(item)));
      out.removeIf(item -> removed.contains(Values.canonical(item)));
      appendAbsent(out, upsert);
      if (column.type().metadata().containsKey("expect.array.uniqueItems")) {
        appendAbsent(out, insert);
      } else {
        out.addAll(insert);
      }
      return out;
    }
    out.removeIf(item -> remove.stream().anyMatch(gone -> sameKeys(item, gone)));
    update.forEach(item -> change(out, item));
    for (Object item : upsert) {
      if (!change(out, item)) {
        out.add(item);
      }
    }
    for (Object item : insert) {
      if (out.stream().noneMatch(known -> sameKeys(known, item))) {
        out.add(item);
      }
    }
    return out;
  }

  private static List<Object> items(Map<String, Object> ops, String op) {
    List<Object> out = new ArrayList<>();
    if (ops.get(op) instanceof List<?> items) {
      out.addAll(items);
    }
    return out;
  }

  private static void appendAbsent(List<Object> out, List<Object> items) {
    Set<String> seen = new HashSet<>();
    out.forEach(item -> seen.add(Values.canonical(item)));
    for (Object item : items) {
      if (seen.add(Values.canonical(item))) {
        out.add(item);
      }
    }
  }

  private boolean sameKeys(Object stored, Object item) {
    if (!(stored instanceof Map<?, ?> a)) {
      return false;
    }
    Map<?, ?> b = (Map<?, ?>) item;
    for (String key : keys) {
      if (a.containsKey(key) != b.containsKey(key) || !Values.same(a.get(key), b.get(key))) {
        return false;
      }
    }
    return true;
  }

  /** Puts the item in place of every stored one with its keys. */
  private boolean change(List<Object> out, Object item) {
    boolean found = false;
    for (int i = 0; i < out.size(); i++) {
      if (sameKeys(out.get(i), item)) {
        found = true;
        Map<String, Object> stored = Values.object(out.get(i));
        Map<String, Object> next = new LinkedHashMap<>();
        if (merge) {
          next.putAll(stored);
        }
        next.putAll(Values.object(item));
        out.set(i, secrets.isEmpty() ? next : keepSecrets(next, stored, ""));
      }
    }
    return found;
  }

  /** Clients cannot send back what they never saw: a write-only field left out keeps its value. */
  private Map<String, Object> keepSecrets(
      Map<String, Object> next, Map<String, Object> stored, String prefix) {
    Map<String, Object> out = new LinkedHashMap<>(next);
    stored.forEach(
        (key, value) -> {
          String path = prefix + key;
          if (!secrets.contains(path)) {
            return;
          }
          if (!next.containsKey(key)) {
            out.put(key, value);
          } else if (next.get(key) instanceof Map && value instanceof Map) {
            out.put(
                key,
                keepSecrets(Values.object(next.get(key)), Values.object(value), path + "."));
          }
        });
    return out;
  }
}
