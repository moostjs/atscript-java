package dev.atscript.db;

import dev.atscript.internal.JsValues;
import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Finds the filter a row is addressed by: from the id in a URL. */
final class RowKeys {
  private static final Pattern UUID =
      Pattern.compile(
          "(?:\\{[\\da-f]{4}(?:-?[\\da-f]{4}){7}\\}|[\\da-f]{4}(?:-?[\\da-f]{4}){7})",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern LONE_PERCENT = Pattern.compile("%(?![0-9a-fA-F]{2})");

  private final AtTable table;
  private final RowIdResolver ids;
  private final List<AtTable.RowId> known;

  /** For clients: a write-only field names no row, as they could try values to find one. */
  RowKeys(AtTable table) {
    this(table, null);
  }

  /** {@code ids} tells the ids rows have now by those clients send, or null for the same. */
  RowKeys(AtTable table, RowIdResolver ids) {
    this(table, ids, table.openIds());
  }

  private RowKeys(AtTable table, RowIdResolver ids, List<AtTable.RowId> known) {
    this.table = table;
    this.ids = ids;
    this.known = known;
  }

  /** For the application itself, which may name a row by any key. */
  static RowKeys own(AtTable table) {
    return new RowKeys(table, null, table.rowIds());
  }

  List<AtTable.RowId> visible(ReadRules rules) {
    List<AtTable.RowId> out = new ArrayList<>();
    for (AtTable.RowId id : known) {
      if (id.primary() || id.fields().stream().allMatch(field -> table.visible(field, rules))) {
        out.add(id);
      }
    }
    return out;
  }

  // ── Ids that change ───────────────────────────────────────────────────────

  /** The {@link #filters} for the id a client sent. */
  List<Map<String, Object>> of(Object id, RowIdUse.Purpose purpose, ReadRules rules) {
    return filters(now(id, purpose, rules), rules);
  }

  /**
   * The id a row has now by the one a client sent: each a text, or texts by the fields of a key.
   *
   * @throws RequestException for fields that are no key
   */
  Object now(Object id, RowIdUse.Purpose purpose, ReadRules rules) {
    if (ids == null) {
      return id;
    }
    Object sent = id instanceof Map<?, ?> given ? named(textsOf(given), rules) : id;
    Object now = resolved(List.of(sent), new RowIdUse(purpose, null, null, rules.scope())).get(0);
    if (sent.equals(now)) {
      return sent;
    }
    boolean valid =
        now instanceof Map<?, ?> key
            ? key.values().stream().allMatch(RowKeys::plain)
                && visible(rules).stream()
                    .anyMatch(one -> key.keySet().equals(Set.copyOf(one.fields())))
            : plain(now);
    if (!valid) {
      throw invalid();
    }
    return texts(now);
  }

  /** The ids rows have now by those a client sent for an action, checked by {@code check}. */
  List<Map<String, Object>> now(
      List<Map<String, Object>> sent, RowIdUse use, RowIds check, ReadRules rules) {
    if (ids == null || sent.isEmpty()) {
      return sent;
    }
    List<?> now = resolved(sent, use);
    try {
      return check.many(now, now.size(), rules);
    } catch (RequestException e) {
      throw invalid();
    }
  }

  /** (what is wrong here is a fault of the server, not of the client) */
  private List<?> resolved(List<?> sent, RowIdUse use) {
    List<?> now = ids.resolve(sent, use);
    if (now == null || now.size() != sent.size()) {
      throw new IllegalStateException("resolveRowIds must return one id for each one it is given");
    }
    return now;
  }

  private static IllegalStateException invalid() {
    return new IllegalStateException("resolveRowIds returned what is no id of a row");
  }

  private static boolean plain(Object value) {
    return value instanceof String || value instanceof Number || value instanceof Boolean;
  }

  /** An id by its values: a text, or texts by the fields of a key. */
  static Object texts(Object id) {
    return id instanceof Map<?, ?> key ? textsOf(key) : text(id);
  }

  private static Map<String, String> textsOf(Map<?, ?> key) {
    Map<String, String> out = new LinkedHashMap<>();
    key.forEach((field, value) -> out.put((String) field, text(value)));
    return out;
  }

  private static String text(Object value) {
    return value instanceof Double n ? JsValues.number(n) : String.valueOf(value);
  }

  // ── Filters ───────────────────────────────────────────────────────────────

  /** What {@link #scalar} or {@link #compound} gives for an id: a text, or texts by fields. */
  List<Map<String, Object>> filters(Object id, ReadRules rules) {
    return id instanceof Map<?, ?> key ? compound(textsOf(key), rules) : scalar((String) id, rules);
  }

  /** The filters a single value may stand for, in the order they are tried. */
  List<Map<String, Object>> scalar(String id, ReadRules rules) {
    List<String> preferred = table.preferredId();
    if (preferred.size() == 1 && !preferred.equals(table.primaryKey())) {
      return key(preferred, Map.of(preferred.get(0), id));
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (AtTable.RowId rowId : visible(rules)) {
      if (rowId.fields().size() == 1) {
        out.addAll(key(rowId.fields(), Map.of(rowId.fields().get(0), id)));
      }
    }
    return out;
  }

  /** The fields of one key are taken; others beside them mean nothing. */
  private Map<String, String> named(Map<String, String> given, ReadRules rules) {
    for (AtTable.RowId id : visible(rules)) {
      if (given.keySet().containsAll(id.fields())) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String field : id.fields()) {
          fields.put(field, given.get(field));
        }
        return fields;
      }
    }
    throw RequestException.invalidQuery(
        "", "Query params do not match any primary key or unique index");
  }

  List<Map<String, Object>> compound(Map<String, String> given, ReadRules rules) {
    List<AtTable.RowId> ids = visible(rules);
    Map<String, String> fields = named(given, rules);
    if (!table.primaryKey().isEmpty() && fields.keySet().containsAll(table.primaryKey())) {
      List<Map<String, Object>> primary = key(table.primaryKey(), fields);
      if (!primary.isEmpty()) {
        return primary;
      }
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (AtTable.RowId id : ids) {
      if (id.fields().size() == 1 && fields.keySet().containsAll(id.fields())) {
        out.addAll(key(id.fields(), fields));
      }
    }
    for (AtTable.RowId id : ids) {
      if (id.fields().size() > 1
          && (id.primary() || out.isEmpty())
          && fields.keySet().containsAll(id.fields())) {
        out.addAll(key(id.fields(), fields));
      }
    }
    return out;
  }

  /** {@code [{field: value, …}]}, or nothing when a text cannot be a value of its field. */
  List<Map<String, Object>> key(List<String> fields, Map<String, String> texts) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (String field : fields) {
      AtColumn column = table.columns().get(field);
      Object value = column == null ? null : keyValue(column, texts.get(field));
      if (value == null) {
        return List.of();
      }
      out.put(field, value);
    }
    return List.of(out);
  }

  private Object keyValue(AtColumn column, String text) {
    Object value =
        switch (column.design()) {
          case "number" -> column.kinds().accepts(text) ? text : null;
          case "long" -> Numbers.longText(text);
          case "boolean" ->
              text.equals("true") ? Boolean.TRUE : text.equals("false") ? Boolean.FALSE : null;
          case "object", "array" -> null;
          default -> text;
        };
    return value == null || table.view() || refusal(column, value) == null ? value : null;
  }

  /** Why the type of the column cannot hold a value as a key, or null when it can. */
  static String refusal(AtColumn column, Object value) {
    if (column.sqlType().trim().equalsIgnoreCase("UUID")) {
      return value instanceof String text && !UUID.matcher(text).matches() ? "Invalid uuid" : null;
    }
    int bits = column.bits();
    BigInteger integer = bits == 0 ? null : Numbers.integer(value);
    return integer != null && integer.bitLength() >= bits ? "Numeric value out of range" : null;
  }

  /** The fields of a form-encoded text. */
  static Map<String, String> formFields(String text) {
    Map<String, String> out = new LinkedHashMap<>();
    for (String part : text.split("&")) {
      if (part.isEmpty()) {
        continue;
      }
      int eq = part.indexOf('=');
      String key = decode(eq < 0 ? part : part.substring(0, eq));
      if (out.containsKey(key)) {
        throw RequestException.duplicateKey(key);
      }
      out.put(key, eq < 0 ? "" : decode(part.substring(eq + 1)));
    }
    return out;
  }

  /** As a browser reads a form: a {@code %} that starts no escape stays. */
  private static String decode(String text) {
    return text.indexOf('%') < 0 && text.indexOf('+') < 0
        ? text
        : URLDecoder.decode(LONE_PERCENT.matcher(text).replaceAll("%25"), StandardCharsets.UTF_8);
  }
}
