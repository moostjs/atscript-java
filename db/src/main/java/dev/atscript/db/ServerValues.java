package dev.atscript.db;

import dev.atscript.Normalizer;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.bson.types.ObjectId;

/** Sets the values of a table that are the server's to set, and drops those a client may not. */
final class ServerValues {
  /** (with the milliseconds, also when there are none) */
  private static final DateTimeFormatter ISO =
      DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC);

  private final AtTable table;
  private final WriteLayout layout;
  private final Supplier<String> uuids;

  ServerValues(AtTable table, Supplier<String> uuids) {
    this.table = table;
    this.layout = table.writes();
    this.uuids = uuids;
  }

  /** {@code stored}: the row is there already, so a new key would be that of no row. */
  void fillIn(Map<String, Object> row, long now, boolean stored) {
    AtColumn own =
        table.dialect().documents() && !stored ? table.columns().get("_id") : null;
    if (own != null && own.type() != null && MongoValues.objectId(own.type())) {
      // (null: any other than there is)
      if (row.containsKey("_id") && row.get("_id") == null) {
        row.put("_id", new ObjectId().toHexString());
      }
    }
    for (WriteLayout.Default filled : layout.defaults) {
      if (stored && filled.function() != null && table.primaryKey().contains(filled.path())) {
        continue;
      }
      put(
          row,
          filled.path(),
          false,
          () ->
              filled.function() == null
                  ? Values.copy(filled.value())
                  : filled.function().equals("now")
                      ? filled.text() ? ISO.format(Instant.ofEpochMilli(now)) : (Object) now
                      : uuid(filled.path()));
    }
  }

  private Object uuid(String path) {
    AtColumn column = table.columns().get(path);
    return column == null ? uuids.get() : Normalizer.normalize(column.type(), uuids.get());
  }

  /** Drops what an update may not write, and sets the time of objects it does write. */
  void stamp(Map<String, Object> row, long now) {
    row.keySet().removeAll(layout.count);
    row.keySet()
        .removeIf(name -> layout.insertOnly.contains(name) && !layout.createOnly.contains(name));
    for (String path : layout.now) {
      if (path.indexOf('.') > 0) {
        put(row, path, true, () -> now);
      }
    }
  }

  /** Sets a value in every object at the path before its last name: also in lists and operators. */
  private static void put(Object at, String path, boolean always, Supplier<Object> value) {
    if (at instanceof List<?> items) {
      items.forEach(item -> put(item, path, always, value));
      return;
    }
    if (!(at instanceof Map)) {
      return;
    }
    Map<String, Object> object = Values.object(at);
    int dot = path.indexOf('.');
    if (dot < 0) {
      if (always || !object.containsKey(path)) {
        object.put(path, value.get());
      }
      return;
    }
    Object next = object.get(path.substring(0, dot));
    String rest = path.substring(dot + 1);
    if (always
        && next instanceof Map<?, ?> ops
        && ops.keySet().stream().anyMatch(op -> ((String) op).startsWith("$"))) {
      ops.forEach(
          (op, items) -> {
            if (!op.equals("$remove")) {
              put(items, rest, true, value);
            }
          });
    } else {
      put(next, rest, always, value);
    }
  }

  /** Removes the value at a path, in lists and operators too; {@code emptyOnly}: only {@code {}}. */
  private static void drop(Object at, String path, boolean emptyOnly) {
    if (at instanceof List<?> items) {
      items.forEach(item -> drop(item, path, emptyOnly));
      return;
    }
    if (!(at instanceof Map)) {
      return;
    }
    Map<String, Object> object = Values.object(at);
    int dot = path.indexOf('.');
    String name = dot < 0 ? path : path.substring(0, dot);
    if (!object.containsKey(name)) {
      object.forEach(
          (op, items) -> {
            if (op.startsWith("$") && items instanceof List) {
              drop(items, path, emptyOnly);
            }
          });
    } else if (dot > 0) {
      drop(object.get(name), path.substring(dot + 1), emptyOnly);
    } else if (!emptyOnly || object.get(name) instanceof Map<?, ?> map && map.isEmpty()) {
      object.remove(name);
    }
  }

  private boolean mergedThroughout(String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!layout.merge.contains(path.substring(0, dot))) {
        return false;
      }
    }
    return true;
  }

  /** Drops the fields that are declared but not stored. */
  void dropIgnored(Map<String, Object> row) {
    layout.ignored.forEach(path -> drop(row, path, false));
  }

  /** Drops the objects a patch merges nothing into. */
  void dropEmpty(Map<String, Object> patch) {
    layout.merge.stream()
        .filter(this::mergedThroughout)
        .sorted((a, b) -> b.length() - a.length())
        .forEach(path -> drop(patch, path, true));
  }
}
