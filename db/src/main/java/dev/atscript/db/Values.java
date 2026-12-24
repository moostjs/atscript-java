package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Plain JSON values, handled as the TypeScript side handles them. */
final class Values {
  /** {@code {"$inc": 2}} and its kin. */
  record FieldOp(boolean multiply, double operand) {}

  private Values() {}

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }

  /** The field operation a value is, or null. */
  static FieldOp fieldOp(Object value) {
    if (!(value instanceof Map<?, ?> map) || map.size() != 1) {
      return null;
    }
    Map.Entry<?, ?> only = map.entrySet().iterator().next();
    if (!(only.getValue() instanceof Number n)) {
      return null;
    }
    return switch ((String) only.getKey()) {
      case "$inc" -> new FieldOp(false, n.doubleValue());
      case "$dec" -> new FieldOp(false, -n.doubleValue());
      case "$mul" -> new FieldOp(true, n.doubleValue());
      default -> null;
    };
  }

  /** The value with objects and lists of its own, to be changed freely. */
  static Object copy(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>(map.size() * 4 / 3 + 1);
      map.forEach((key, item) -> out.put((String) key, copy(item)));
      return out;
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>(list.size());
      list.forEach(item -> out.add(copy(item)));
      return out;
    }
    return value;
  }

  /** {@code a === b} for values that are no objects; two objects are never the same. */
  static boolean same(Object a, Object b) {
    if (a instanceof Number x) {
      return b instanceof Number y && x.doubleValue() == y.doubleValue();
    }
    return a == null ? b == null : !(a instanceof Map || a instanceof List) && a.equals(b);
  }

  /** The same text for equal values, whatever the order of their keys. */
  static String canonical(Object value) {
    return AtJson.write(sorted(value));
  }

  private static Object sorted(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(Values::sorted).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new TreeMap<>();
      map.forEach((key, item) -> out.put((String) key, sorted(item)));
      return out;
    }
    return value;
  }

  /** The value at a dotted path through objects; null when there is none. */
  static Object at(Map<String, Object> row, String path) {
    Object value = row;
    int from = 0;
    while (true) {
      if (!(value instanceof Map<?, ?> map)) {
        return null;
      }
      int dot = path.indexOf('.', from);
      value = map.get(dot < 0 ? path.substring(from) : path.substring(from, dot));
      if (dot < 0) {
        return value;
      }
      from = dot + 1;
    }
  }

  /** Whether the object at the path before its last name has that name. */
  static boolean has(Map<String, Object> row, String path) {
    int dot = path.lastIndexOf('.');
    return (dot < 0 ? row : at(row, path.substring(0, dot))) instanceof Map<?, ?> map
        && map.containsKey(path.substring(dot + 1));
  }

  /** Takes the field at a path out of its object. */
  static void remove(Map<String, Object> row, String path) {
    int dot = path.lastIndexOf('.');
    if ((dot < 0 ? row : at(row, path.substring(0, dot))) instanceof Map<?, ?> map) {
      map.remove(path.substring(dot + 1));
    }
  }

  /** The text two keys share when they are the same key. */
  static String keyText(Object value) {
    return JsValues.string(value);
  }
}
