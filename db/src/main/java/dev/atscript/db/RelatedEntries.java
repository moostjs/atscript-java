package dev.atscript.db;

import dev.atscript.ValidationException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Reads what a request says about related rows: which relation, which operator, which key. */
final class RelatedEntries {
  /** What a write does with a list of related rows, in the order it is done. */
  static final List<String> OPS =
      List.of("$replace", "$remove", "$update", "$upsert", "$insert");

  static boolean to(AtTable.Relation relation) {
    return relation.direction().equals("to");
  }

  static boolean from(AtTable.Relation relation) {
    return relation.direction().equals("from");
  }

  static boolean carry(List<Map<String, Object>> rows, AtTable.Relation relation) {
    return rows.stream().anyMatch(row -> row.get(relation.name()) != null);
  }

  /** The entries of a list, by what is to be done with them. */
  static Map<String, List<?>> ops(Object value, WriteMode mode) {
    if (value instanceof List<?> list) {
      return Map.of(mode == WriteMode.INSERT ? "$insert" : "$replace", list);
    }
    Map<String, List<?>> out = new HashMap<>();
    if (value instanceof Map<?, ?> given) {
      for (String op : OPS) {
        if (given.get(op) instanceof List<?> list) {
          out.put(op, list);
        }
      }
    }
    return out;
  }

  static List<Map<String, Object>> objects(List<?> entries) {
    return entries == null
        ? List.of()
        : entries.stream().filter(Map.class::isInstance).map(Values::object).toList();
  }

  /** The row that {@code row} refers to, when it is given inside it, or null. */
  static Map<String, Object> target(Map<String, Object> row, AtTable.Relation relation) {
    return row.get(relation.name()) instanceof Map<?, ?> given ? Values.object(given) : null;
  }

  /** Tells refusals of related rows from the row they are in. */
  static <T> T inside(String relation, Supplier<T> work) {
    try {
      return work.get();
    } catch (RequestException e) {
      throw e.below(relation);
    } catch (ValidationException e) {
      throw new ValidationException(
          e.errors().stream()
              .map(error -> error.at(RequestException.below(relation, error.path())))
              .toList());
    }
  }

  static void inside(String relation, Runnable work) {
    inside(
        relation,
        () -> {
          work.run();
          return null;
        });
  }

  static boolean same(Object a, Object b) {
    return a != null && b != null && Values.keyText(a).equals(Values.keyText(b));
  }

  /** One text for the values of a key. */
  static String text(Map<String, Object> row, List<String> key) {
    StringBuilder out = new StringBuilder();
    for (String field : key) {
      out.append(out.isEmpty() ? "" : "\0");
      out.append(row.containsKey(field) ? Values.keyText(row.get(field)) : "undefined");
    }
    return out.toString();
  }

  static boolean keyed(Map<String, Object> row, List<String> key) {
    return !key.isEmpty() && row.keySet().containsAll(key);
  }

  /** Whether an entry of a linked row names one there is. */
  static boolean existing(Map<?, ?> entry, List<String> key) {
    return !key.isEmpty() && key.stream().allMatch(field -> entry.get(field) != null);
  }

  /** What an entry of a linked row makes of that row; null when it only links it, or no more. */
  static WriteMode linked(String op, Map<?, ?> entry, List<String> key) {
    if (op.equals("$remove")) {
      return null;
    }
    if (op.equals("$update")) {
      return WriteMode.PATCH;
    }
    if (!existing(entry, key)) {
      return WriteMode.INSERT;
    }
    if (op.equals("$upsert")) {
      return WriteMode.PATCH;
    }
    return op.equals("$replace") && !key.containsAll(entry.keySet()) ? WriteMode.REPLACE : null;
  }

  static Map<String, Object> only(Map<String, Object> row, List<String> fields) {
    Map<String, Object> out = new LinkedHashMap<>();
    fields.forEach(field -> out.put(field, row.get(field)));
    return out;
  }

  static Map<String, Object> any(List<Map<String, Object>> filters) {
    return filters.size() == 1 ? filters.get(0) : Map.of("$or", filters);
  }

  static Map<String, Object> both(Map<String, Object> a, Map<String, Object> b) {
    return a == null ? b : Map.of("$and", List.of(a, b));
  }

  static Map<String, Object> with(Object entry, String field, Object value) {
    Map<String, Object> out = new LinkedHashMap<>(Values.object(entry));
    out.put(field, value);
    return out;
  }

  static List<Map<String, Object>> with(List<?> entries, String field, Object value) {
    List<Map<String, Object>> out = new ArrayList<>(entries.size());
    entries.forEach(entry -> out.add(with(entry, field, value)));
    return out;
  }

  static List<String> together(List<String> fields, String more) {
    Set<String> out = new LinkedHashSet<>(fields);
    out.add(more);
    return List.copyOf(out);
  }

  /** A key that must be known by now. */
  static Object known(Object value, String relation, String field) {
    if (value == null) {
      throw RequestException.missingTarget(
          relation, "Cannot resolve \"" + field + "\" of the row \"" + relation + "\" links to");
    }
    return value;
  }

  /**
   * The stored rows that entries name by their keys, as the database compares them: {@code "ABC"}
   * may be the key of {@code "abc"}. Those that name none are left out.
   */
  static Map<Object, Map<String, Object>> stored(
      RowWriter writer,
      List<Map<String, Object>> entries,
      List<String> select,
      Map<String, Object> within,
      ReadRules reads) {
    Map<Object, Map<String, Object>> out = new IdentityHashMap<>();
    if (entries.isEmpty()) {
      return out;
    }
    List<String> key = writer.table().primaryKey();
    List<Map<String, Object>> filters = entries.stream().map(entry -> only(entry, key)).toList();
    Map<String, Map<String, Object>> found = new HashMap<>();
    for (Map<String, Object> row : writer.find(select, both(within, any(filters)), reads, "")) {
      found.put(text(row, key), row);
    }
    List<Map<String, Object>> missed = new ArrayList<>();
    for (Map<String, Object> entry : entries) {
      Map<String, Object> row = found.get(text(entry, key));
      if (row != null) {
        out.put(entry, row);
      } else {
        missed.add(entry);
      }
    }
    out.putAll(alike(writer, missed, select, within, reads));
    return out;
  }

  /** {@link #stored} for entries whose keys are no stored ones to the letter. */
  static Map<Object, Map<String, Object>> alike(
      RowWriter writer,
      List<Map<String, Object>> entries,
      List<String> select,
      Map<String, Object> within,
      ReadRules reads) {
    Map<Object, Map<String, Object>> out = new IdentityHashMap<>();
    List<String> key = writer.table().primaryKey();
    List<Map<String, Object>> texts =
        entries.stream()
            .filter(entry -> key.stream().anyMatch(field -> entry.get(field) instanceof String))
            .toList();
    if (texts.isEmpty()) {
      return out;
    }
    List<Map<String, Object>> filters = texts.stream().map(entry -> only(entry, key)).toList();
    List<Map<String, Object>> found =
        writer.find(select, both(within, any(filters)), reads, "");
    for (int i = 0; i < texts.size() && !found.isEmpty(); i++) {
      List<Map<String, Object>> own =
          texts.size() == 1
              ? found
              : writer.find(select, both(within, filters.get(i)), reads, " LIMIT 1");
      if (!own.isEmpty()) {
        out.put(texts.get(i), own.get(0));
      }
    }
    return out;
  }

  /** Whether the database takes two values of a field for the same. */
  static boolean sameStored(RowWriter writer, String field, Object stored, Object given) {
    return same(stored, given)
        || stored instanceof String
            && given instanceof String
            && writer.count(both(Map.of(field, stored), Map.of(field, given))) > 0;
  }

  static RequestException conflict(AtTable.Relation relation, String message) {
    return RequestException.conflict(
        "CONFLICT", List.of(RequestException.entry(relation.name(), message, null, null)));
  }

  static Map<String, Object> parentIs(String field, Object parent) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(field, parent);
    return out;
  }

  private RelatedEntries() {}
}
