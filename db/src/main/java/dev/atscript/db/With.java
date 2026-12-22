package dev.atscript.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** An entry of a {@code $with}: a relation, and which of its rows to load with what of them. */
record With(
    String name, Map<String, Object> filter, Map<String, Object> controls, List<With> with) {
  /** Each level repeats a related row under every row it belongs to. */
  private static final int MAX_DEPTH = 4;

  /**
   * The entries of a parsed {@code $with}. {@code a.b} is {@code b} inside {@code a}; of a relation
   * named several times the first filter and controls count, and all that is inside is loaded.
   *
   * @throws RequestException when they are too deep
   */
  static List<With> of(Object parsed) {
    return parsed instanceof List<?> list ? of(list, 1) : List.of();
  }

  private static List<With> of(List<?> parsed, int level) {
    Map<String, Map<String, Object>> entries = new LinkedHashMap<>();
    for (Object raw : parsed) {
      Map<String, Object> given = object(raw);
      String name = (String) given.get("name");
      int dot = name.indexOf('.');
      Map<String, Object> controls = new LinkedHashMap<>();
      List<Object> inside = new ArrayList<>();
      if (dot < 0) {
        controls.putAll(object(given.get("controls")));
        if (controls.remove("$with") instanceof List<?> with) {
          inside.addAll(with);
        }
      } else {
        Map<String, Object> rest = new LinkedHashMap<>(given);
        rest.put("name", name.substring(dot + 1));
        inside.add(rest);
      }
      Map<String, Object> entry =
          entries.computeIfAbsent(
              dot < 0 ? name : name.substring(0, dot), k -> new LinkedHashMap<>());
      if (dot < 0) {
        entry.putIfAbsent("filter", given.get("filter"));
      }
      object(entry.computeIfAbsent("controls", k -> new LinkedHashMap<>()))
          .forEach((key, value) -> controls.put(key, value));
      entry.put("controls", controls);
      list(entry.computeIfAbsent("with", k -> new ArrayList<>())).addAll(inside);
    }
    List<With> out = new ArrayList<>();
    entries.forEach(
        (name, entry) -> {
          if (level > MAX_DEPTH) {
            throw RequestException.invalidQuery(
                "$with",
                "$with nests at most " + MAX_DEPTH + " levels deep (\"" + name + "\" is level "
                    + level + ")");
          }
          Map<String, Object> filter = object(entry.get("filter"));
          out.add(
              new With(
                  name,
                  filter == null ? Map.of() : filter,
                  object(entry.get("controls")),
                  of(list(entry.get("with")), level + 1)));
        });
    return out;
  }

  /** The entries as plain values, to validate. */
  static List<Object> values(List<With> entries) {
    List<Object> out = new ArrayList<>();
    for (With entry : entries) {
      Map<String, Object> controls = new LinkedHashMap<>(entry.controls);
      if (!entry.with.isEmpty()) {
        controls.put("$with", values(entry.with));
      }
      out.add(Map.of("name", entry.name, "filter", entry.filter, "controls", controls));
    }
    return out;
  }

  /** How many of the related rows of each row to leave out first, or null. */
  Long skip() {
    return number("$skip") == null || number("$skip") == 0 ? null : number("$skip");
  }

  /** How many related rows of each row to load, or null for all. */
  Long limit() {
    return number("$limit");
  }

  private Long number(String control) {
    return controls.get(control) instanceof Number n ? n.longValue() : null;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object raw) {
    return (List<Object>) raw;
  }
}
