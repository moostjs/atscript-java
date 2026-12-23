package dev.atscript.db;

import dev.atscript.AtDef;
import dev.atscript.AtJson;
import dev.atscript.AtNode;
import dev.atscript.internal.JsValues;
import dev.atscript.query.RegExpValue;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The values a filter may compare a column with. A value that cannot be one of the column's is
 * refused before the database sees it: engines differ in what they would make of it.
 */
final class ValueKinds {
  private enum Kind {
    STRING("a string"),
    NUMBER("a number"),
    INTEGER("an integer"),
    DECIMAL("a decimal (number or numeric string)"),
    LONG("a 64-bit integer (integer string or safe integer)"),
    BOOLEAN("a boolean"),
    /** Not checked. */
    ANY("");

    final String label;

    Kind(String label) {
      this.label = label;
    }
  }

  private static final Set<String> COMPARE =
      Set.of("$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$in", "$nin");
  private static final List<String> OPS =
      List.of(
          "$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$in", "$nin", "$regex", "$exists", "$size",
          "$geoWithin");
  private static final int MAX_DEPTH = 8;

  // (in the order the type names them: messages list them so)
  private final List<Kind> kinds = new ArrayList<>();
  private boolean timestamp;
  /** A pattern is matched with the digits of the integer. */
  private boolean integerText;
  private boolean point;

  private ValueKinds() {}

  static ValueKinds of(AtColumn column) {
    ValueKinds out = new ValueKinds();
    out.point = column.point() && !column.encrypted();
    if (column.storage() == AtColumn.Storage.JSON || column.within() || out.point
        || column.encrypted()) {
      out.kinds.add(Kind.ANY);
      return out;
    }
    AtNode type = column.type();
    out.collect(type, 0);
    boolean generated =
        "increment".equals(column.defaultKind()) || "now".equals(column.defaultKind());
    if (generated || type.meta("db.agg.count") != null || type.meta("db.agg.countDistinct") != null) {
      if (out.kinds.remove(Kind.NUMBER)) {
        out.add(Kind.INTEGER);
      }
    }
    if (out.kinds.isEmpty()) {
      out.kinds.add(Kind.ANY);
    }
    out.integerText = isIntegerText(type);
    return out;
  }

  /**
   * The values of a computed column: a {@code count}, a {@code number}, {@code decimal}, {@code
   * long}, {@code longs} for a sum of them, a {@code boolean} or {@code text}; any for null.
   */
  static ValueKinds computed(String kind) {
    ValueKinds out = new ValueKinds();
    switch (kind == null ? "" : kind) {
      case "count" -> out.kinds.add(Kind.INTEGER);
      case "number" -> out.kinds.add(Kind.NUMBER);
      case "decimal" -> out.kinds.add(Kind.DECIMAL);
      case "long" -> out.kinds.add(Kind.LONG);
      // (a sum may be larger than any of them)
      case "longs" -> out.kinds.addAll(List.of(Kind.LONG, Kind.INTEGER));
      case "boolean" -> out.kinds.add(Kind.BOOLEAN);
      case "text" -> out.kinds.add(Kind.STRING);
      default -> out.kinds.add(Kind.ANY);
    }
    return out;
  }

  private void add(Kind kind) {
    if (!kinds.contains(kind)) {
      kinds.add(kind);
    }
  }

  private void collect(AtNode node, int depth) {
    AtDef def = node.type();
    if (depth > MAX_DEPTH) {
      add(Kind.ANY);
      return;
    }
    switch (def.kind()) {
      case FINAL -> {
        switch (def.designType()) {
          case "string" -> add(Kind.STRING);
          case "number" -> {
            boolean time = def.tags().contains("timestamp");
            timestamp |= time;
            add(time || def.tags().contains("int") || node.meta("expect.int") != null
                ? Kind.INTEGER
                : Kind.NUMBER);
          }
          case "decimal" -> add(Kind.DECIMAL);
          case "long" -> add(Kind.LONG);
          case "boolean" -> add(Kind.BOOLEAN);
          case "null", "undefined", "never" -> {}
          default -> add(Kind.ANY);
        }
      }
      case UNION -> def.items().forEach(item -> collect(item, depth + 1));
      case ARRAY -> collect(def.of(), depth + 1);
      default -> add(Kind.ANY);
    }
  }

  private static boolean isIntegerText(AtNode node) {
    AtNode type = soleMember(node);
    AtDef def = type.type();
    return def.kind() == AtDef.Kind.FINAL
        && "number".equals(def.designType())
        && def.tags().stream().noneMatch(tag -> tag.equals("timestamp") || tag.equals("created")
            || tag.equals("updated"))
        && node.meta("db.default.now") == null
        && node.meta("db.column.precision") == null
        && (def.tags().contains("int")
            || node.meta("expect.int") != null
            || node.meta("db.default.increment") != null);
  }

  /** {@code T | null} → {@code T}. */
  static AtNode soleMember(AtNode node) {
    if (node.type().kind() != AtDef.Kind.UNION) {
      return node;
    }
    List<AtNode> members =
        node.type().items().stream()
            .filter(
                item ->
                    item.type().kind() != AtDef.Kind.FINAL
                        || !Set.of("null", "undefined").contains(item.type().designType()))
            .toList();
    return members.size() == 1 ? soleMember(members.get(0)) : node;
  }

  // ── Check ─────────────────────────────────────────────────────────────────

  /** Refuses an entry of a filter ({@code {path: value}}) the column cannot be compared with. */
  void check(String path, Object value) {
    if (value instanceof List) {
      throw error(path, null, "a list is no filter value — use $in to match one of several");
    }
    if (!(value instanceof Map<?, ?> ops)) {
      compare(path, null, value);
      return;
    }
    for (Object key : ops.keySet()) {
      String op = (String) key;
      if (!op.startsWith("$")) {
        throw error(
            path,
            null,
            "\"" + op + "\" is no operator — filter inside an object by its dot path (\"" + path
                + "." + op + "\")");
      }
      if (!OPS.contains(op)) {
        throw RequestException.invalidQuery(
            path,
            "Unknown filter operator \"" + op + "\" on \"" + path
                + "\" — the field operators are a closed set: " + String.join(", ", OPS));
      }
      if ((op.equals("$in") || op.equals("$nin")) && !(ops.get(op) instanceof List)) {
        throw error(path, op, "expected a list of values");
      }
    }
    for (Map.Entry<?, ?> entry : ops.entrySet()) {
      String op = (String) entry.getKey();
      Object operand = entry.getValue();
      if (op.equals("$exists")) {
        if (!(operand instanceof Boolean)) {
          throw RequestException.invalidQuery(
              path, "$exists on \"" + path + "\" expects true or false");
        }
      } else if (op.equals("$regex")) {
        pattern(path, op, operand);
      } else if (COMPARE.contains(op)) {
        if (!any() && holdsList(op, operand)) {
          throw error(path, op, "a list is no filter value — use $in to match one of several");
        }
        compare(path, op, operand);
      } else if (op.equals("$geoWithin")) {
        if (!point) {
          String message = "$geoWithin requires a db.geoPoint field; \"" + path + "\" is not one";
          throw RequestException.badRequest(path, message, "FILTER_TYPE_MISMATCH", null);
        }
        GeoSearch.checkCircle(path, operand);
      } else {
        // (only arrays have a size; no such column is filterable)
        throw error(path, op, "not supported by this server");
      }
    }
  }

  private static boolean holdsList(String op, Object operand) {
    return operand instanceof List<?> list
        && (!(op.equals("$in") || op.equals("$nin")) || list.stream().anyMatch(List.class::isInstance));
  }

  private void compare(String path, String op, Object value) {
    if (value instanceof RegExpValue && (op == null || op.equals("$eq") || op.equals("$ne"))) {
      pattern(path, op == null ? "RegExp" : op, value);
      return;
    }
    for (Object one : value instanceof List<?> list ? list : java.util.Collections.singletonList(value)) {
      if (one instanceof RegExpValue) {
        throw error(path, op, "a RegExp is no comparison value — use $regex");
      }
      if (!accepts(one)) {
        throw error(path, op, "expected " + expected() + ", got " + describe(one));
      }
    }
  }

  private void pattern(String path, String op, Object pattern) {
    if (!any() && !integerText && !kinds.contains(Kind.STRING)) {
      throw error(
          path,
          op,
          "a pattern match needs a string or integer field, \"" + path + "\" holds " + expected());
    }
    if (!(pattern instanceof String) && !(pattern instanceof RegExpValue)) {
      throw error(path, op, "expected a regular expression, got " + describe(pattern));
    }
  }

  private boolean any() {
    return kinds.contains(Kind.ANY);
  }

  /** Whether a pattern is matched with the digits of an integer. */
  boolean integerText() {
    return integerText;
  }

  /** Whether the column may hold {@code value}, or a text that denotes one of its values. */
  boolean accepts(Object value) {
    return value == null || any() || kinds.stream().anyMatch(kind -> accepts(kind, value));
  }

  private static boolean accepts(Kind kind, Object value) {
    return switch (kind) {
      case ANY -> true;
      case STRING ->
          value instanceof String || value instanceof Number || value instanceof Boolean;
      case NUMBER, DECIMAL ->
          value instanceof Number n
              ? Double.isFinite(n.doubleValue())
              : value instanceof String text
                  && Numbers.isDecimalText(text)
                  && (kind == Kind.DECIMAL || Numbers.isFiniteText(text));
      case INTEGER ->
          value instanceof Number n
              ? Numbers.isIntegral(n)
              : value instanceof String text
                  && Numbers.isIntegerText(text)
                  && Numbers.isFiniteText(text);
      case LONG -> Numbers.longText(value) != null;
      case BOOLEAN ->
          value instanceof Boolean
              || value instanceof Number n && (n.doubleValue() == 0 || n.doubleValue() == 1);
    };
  }

  private String expected() {
    return String.join(
        " or ",
        kinds.stream()
            .map(
                kind ->
                    kind == Kind.INTEGER && timestamp
                        ? "an integer (epoch milliseconds)"
                        : kind.label)
            .toList());
  }

  private static String describe(Object value) {
    if (value instanceof String text) {
      return AtJson.write(text.length() > 40 ? text.substring(0, 40) + "…" : text);
    }
    return value instanceof Map ? "an object" : JsValues.string(value);
  }

  private static RequestException error(String path, String op, String message) {
    return RequestException.invalidQuery(
        path,
        "Invalid filter value for \"" + path + "\"" + (op == null ? "" : " (" + op + ")") + ": "
            + message);
  }

  // ── Convert ───────────────────────────────────────────────────────────────

  /**
   * An accepted value as the one of the column's kind it denotes: {@code "5"} as a number on a
   * number, 123 as a text on a string, 1 as true on a boolean. A column of several kinds compares
   * with the value as given.
   */
  Object convert(Object value) {
    if (value == null || any()) {
      return value;
    }
    if (EnumSet.of(Kind.NUMBER, Kind.INTEGER).containsAll(kinds)) {
      return Numbers.toNumber(value);
    }
    if (kinds.size() > 1) {
      boolean longs = kinds.contains(Kind.LONG) && Numbers.integer(value) != null;
      return longs ? Numbers.integer(value).toString() : value;
    }
    return switch (kinds.get(0)) {
      case STRING -> value instanceof String ? value : JsValues.string(value);
      case BOOLEAN -> value instanceof Number n ? (Object) (n.doubleValue() == 1) : value;
      case DECIMAL -> value instanceof Number n ? Numbers.decimalText(n) : value;
      case LONG -> Numbers.longText(value);
      default -> value;
    };
  }
}
