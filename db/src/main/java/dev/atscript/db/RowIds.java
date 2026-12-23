package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/** Ids of rows as JSON objects, {@code {"id": 1}}: checks them and finds the rows they name. */
final class RowIds {
  /** Every database limits the parameters of a statement. */
  private static final int MAX_AT_ONCE = 5000;

  private final AtTable table;
  private final RowSource source;
  private final RowKeys keys;

  RowIds(RowSource source, RowKeys keys) {
    this.table = source.table;
    this.source = source;
    this.keys = keys;
  }

  // ── Checks ────────────────────────────────────────────────────────────────

  /**
   * The ids rows have now by checked ones of an action.
   *
   * @throws IllegalStateException when the application gives none
   */
  List<Map<String, Object>> now(List<Map<String, Object>> sent, RowIdUse use, ReadRules rules) {
    return keys.now(sent, use, this, rules);
  }

  Map<String, Object> one(Object id, ReadRules rules) {
    List<Map<String, Object>> errors = new ArrayList<>();
    check(id, "", keys.visible(rules), errors);
    refuse(errors);
    return Values.object(id);
  }

  List<Map<String, Object>> many(Object ids, int max, ReadRules rules) {
    return many(ids, max, rules, List.of());
  }

  /** {@code named} are more fields a row may be named by, or none. */
  List<Map<String, Object>> many(Object ids, int max, ReadRules rules, List<String> named) {
    if (!(ids instanceof List<?> list)) {
      throw bad("Expected JSON array of identifier objects");
    }
    if (list.size() > max) {
      throw bad("Too many identifiers: " + list.size() + " (at most " + max + " per request)");
    }
    List<Map<String, Object>> errors = new ArrayList<>();
    List<AtTable.RowId> known = new ArrayList<>(keys.visible(rules));
    if (!named.isEmpty()
        && known.stream().noneMatch(one -> Set.copyOf(one.fields()).equals(Set.copyOf(named)))) {
      known.add(new AtTable.RowId(named, ""));
    }
    for (int i = 0; i < list.size(); i++) {
      check(list.get(i), "[" + i + "]", known, errors);
    }
    refuse(errors);
    return list.stream().map(Values::object).toList();
  }

  private static RequestException bad(String message) {
    return RequestException.badIds(List.of(entry("", message)));
  }

  private static void refuse(List<Map<String, Object>> errors) {
    if (!errors.isEmpty()) {
      throw RequestException.badIds(errors);
    }
  }

  private static Map<String, Object> entry(String path, String message) {
    Map<String, Object> entry = RequestException.entry(path, message, null, null);
    entry.put("details", List.of());
    return entry;
  }

  private void check(
      Object id, String at, List<AtTable.RowId> known, List<Map<String, Object>> errors) {
    if (!(id instanceof Map<?, ?> given)) {
      errors.add(entry(at, "Expected JSON object for row identifier"));
      return;
    }
    if (known.isEmpty()) {
      errors.add(entry(at, "Table has no identifier configured"));
      return;
    }
    List<String> fields = null;
    for (AtTable.RowId one : known) {
      if (given.size() == one.fields().size() && given.keySet().containsAll(one.fields())) {
        fields = one.fields();
      }
    }
    if (fields == null) {
      List<String> all =
          known.stream().map(one -> "[" + String.join(", ", one.fields()) + "]").toList();
      errors.add(
          entry(at, "Identifier fields must exactly match one of: " + String.join(", ", all)));
      return;
    }
    for (String field : fields) {
      Object value = given.get(field);
      String expected = problem(value, table.columns().get(field));
      if (expected != null) {
        errors.add(
            entry(
                at.isEmpty() ? field : at + "." + field,
                "Expected identifier value to be " + expected + ", got " + kind(value)));
      }
    }
  }

  /** What a value of an id should be, or null when it is that. */
  private static String problem(Object value, AtColumn column) {
    if (value instanceof Map || value instanceof List) {
      return "a scalar";
    }
    String design = column == null ? "string" : column.design();
    return switch (design) {
      case "string" -> value instanceof String ? null : design;
      case "number" -> value instanceof Number ? null : design;
      case "boolean" -> value instanceof Boolean ? null : design;
      case "long" ->
          value instanceof String text && text.equals(Numbers.longText(text))
              ? null
              : "a long (canonical integer text)";
      default -> null;
    };
  }

  private static String kind(Object value) {
    return value == null
        ? "null"
        : value instanceof List
            ? "array"
            : value instanceof Map
                ? "object"
                : value instanceof String ? "string" : value instanceof Number ? "number" : "boolean";
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /** The same text for ids that name the same row by the same key. */
  static String text(Map<String, Object> id) {
    StringBuilder out = new StringBuilder();
    new TreeMap<>(id)
        .forEach(
            (field, value) ->
                out.append(field).append('\u001f').append(Values.keyText(value)).append('\u001e'));
    return out.toString();
  }

  /**
   * The rows of {@code ids} that meet a condition too, one for each id: null where there is none.
   * {@code columns} are read, and the fields of the ids. {@code most} limits a statement whose
   * condition could make the database read many rows; null for no limit.
   */
  List<Map<String, Object>> find(
      List<Map<String, Object>> ids, Condition within, List<AtColumn> columns, Long most) {
    Map<String, Map<String, Object>> distinct = new LinkedHashMap<>();
    Set<List<String>> shapes = new LinkedHashSet<>();
    List<String> texts = new ArrayList<>(ids.size());
    for (Map<String, Object> id : ids) {
      String text = text(id);
      texts.add(text);
      if (distinct.putIfAbsent(text, id) == null) {
        shapes.add(List.copyOf(id.keySet()));
      }
    }
    Set<AtColumn> read = new LinkedHashSet<>(columns);
    shapes.forEach(shape -> read.addAll(table.columns(shape)));
    List<AtColumn> all = List.copyOf(read);
    Map<String, Map<String, Object>> found = new HashMap<>();
    List<Map<String, Object>> wanted = List.copyOf(distinct.values());
    for (int from = 0; from < wanted.size(); from += MAX_AT_ONCE) {
      List<Map<String, Object>> part =
          wanted.subList(from, Math.min(from + MAX_AT_ONCE, wanted.size()));
      Map<String, Object> filter = any(part, shapes);
      source.gate.values(filter);
      Condition where = source.where(filter, ReadRules.ALL, null).and(within);
      for (Map<String, Object> row :
          source.find(all, List.of(), where, List.of(), most, null).rows()) {
        for (List<String> shape : shapes) {
          found.putIfAbsent(text(key(row, shape)), row);
        }
      }
    }
    // (not a stream: it takes no null)
    List<Map<String, Object>> out = new ArrayList<>(ids.size());
    texts.forEach(text -> out.add(found.get(text)));
    return out;
  }

  static Map<String, Object> key(Map<String, Object> row, List<String> fields) {
    Map<String, Object> out = new LinkedHashMap<>();
    fields.forEach(field -> out.put(field, Values.at(row, field)));
    return out;
  }

  /** The filter any of the ids meets. */
  private static Map<String, Object> any(List<Map<String, Object>> ids, Set<List<String>> shapes) {
    if (ids.size() == 1) {
      return ids.get(0);
    }
    if (shapes.size() == 1 && ids.get(0).size() == 1) {
      String field = ids.get(0).keySet().iterator().next();
      return Map.of(field, Map.of("$in", ids.stream().map(id -> id.get(field)).toList()));
    }
    return Map.of("$or", ids);
  }

  /** The filter none of the ids meets, or null without any. */
  Map<String, Object> none(List<Map<String, Object>> ids) {
    if (ids.isEmpty()) {
      return null;
    }
    // (nothing is known to differ from NULL: a row without a value in a key is let in by name)
    Map<Set<String>, List<Map<String, Object>>> byOpen = new LinkedHashMap<>();
    for (Map<String, Object> id : ids) {
      Set<String> open = new TreeSet<>(id.keySet());
      table.primaryKey().forEach(open::remove);
      byOpen.computeIfAbsent(open, key -> new ArrayList<>()).add(id);
    }
    List<Object> parts = new ArrayList<>();
    byOpen.forEach(
        (open, group) -> {
          Map<String, Object> others = Map.of("$not", Map.of("$or", group));
          if (open.isEmpty()) {
            parts.add(others);
            return;
          }
          List<Object> either = new ArrayList<>();
          for (String field : open) {
            Map<String, Object> absent = new LinkedHashMap<>();
            absent.put(field, null);
            either.add(absent);
          }
          either.add(others);
          parts.add(Map.of("$or", either));
        });
    return parts.size() == 1 ? Values.object(parts.get(0)) : Map.of("$and", parts);
  }
}
