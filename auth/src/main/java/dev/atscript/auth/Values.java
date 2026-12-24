package dev.atscript.auth;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Rows and patches as maps. */
final class Values {
  private Values() {}

  @SuppressWarnings("unchecked")
  static Map<String, Object> map(Object value) {
    return value == null ? Map.of() : (Map<String, Object>) value;
  }

  static List<Map<String, Object>> maps(Object value) {
    return value instanceof List<?> list ? list.stream().map(Values::map).toList() : List.of();
  }

  static boolean is(Object value) {
    return value instanceof String text ? !text.isEmpty() : Boolean.TRUE.equals(value);
  }

  static long number(Object value) {
    return value instanceof Number number ? number.longValue() : 0;
  }

  /** A text, or null where it is empty. */
  static String text(Object value) {
    return value instanceof String text && !text.isEmpty() ? text : null;
  }

  /** Names and values by turns; a value may be null. */
  static Map<String, Object> of(Object... entries) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < entries.length; i += 2) {
      out.put((String) entries[i], entries[i + 1]);
    }
    return out;
  }

  static Map<String, Object> with(Map<String, Object> map, String name, Object value) {
    Map<String, Object> out = new LinkedHashMap<>(map);
    out.put(name, value);
    return out;
  }
}
