package dev.atscript.db;

import java.math.BigInteger;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Finds the filter a row is addressed by: from the id in a URL. */
final class RowKeys {
  private static final Pattern UUID =
      Pattern.compile(
          "(?:\\{[\\da-f]{4}(?:-?[\\da-f]{4}){7}\\}|[\\da-f]{4}(?:-?[\\da-f]{4}){7})",
          Pattern.CASE_INSENSITIVE);
  private static final Pattern LONE_PERCENT = Pattern.compile("%(?![0-9a-fA-F]{2})");

  private final AtTable table;

  RowKeys(AtTable table) {
    this.table = table;
  }

  List<AtTable.RowId> visible(ReadRules rules) {
    List<AtTable.RowId> out = new ArrayList<>();
    for (AtTable.RowId id : table.rowIds()) {
      if (id.primary() || id.fields().stream().allMatch(field -> table.visible(field, rules))) {
        out.add(id);
      }
    }
    return out;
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

  List<Map<String, Object>> compound(Map<String, String> given, ReadRules rules) {
    List<AtTable.RowId> ids = visible(rules);
    // (the fields of one key are taken; others beside them mean nothing)
    Map<String, String> fields = null;
    for (AtTable.RowId id : ids) {
      if (fields == null && given.keySet().containsAll(id.fields())) {
        fields = new LinkedHashMap<>();
        for (String field : id.fields()) {
          fields.put(field, given.get(field));
        }
      }
    }
    if (fields == null) {
      throw RequestException.invalidQuery(
          "", "Query params do not match any primary key or unique index");
    }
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
  private List<Map<String, Object>> key(List<String> fields, Map<String, String> texts) {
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
    String type = column.sqlType().trim().toUpperCase(Locale.ROOT);
    if (type.equals("UUID")) {
      return value instanceof String text && !UUID.matcher(text).matches() ? "Invalid uuid" : null;
    }
    int bits = integerBits(type);
    BigInteger integer = bits == 0 ? null : Numbers.integer(value);
    return integer != null && integer.bitLength() >= bits ? "Numeric value out of range" : null;
  }

  private static int integerBits(String type) {
    return switch (type) {
      case "SMALLINT", "INT2", "SMALLSERIAL" -> 16;
      case "INTEGER", "INT", "INT4", "SERIAL" -> 32;
      case "BIGINT", "INT8", "BIGSERIAL" -> 64;
      default -> 0;
    };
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
