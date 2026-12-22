package dev.atscript.query;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads a URL query string: {@code age>=18&$select=name&$sort=-age&$limit=10}. A query is plain
 * values: {@code Map<String, Object>}, {@code List<Object>}, {@code String}, {@code Number} (a Long
 * for a safe integer, else a Double), {@code Boolean} and {@code null}.
 */
public final class QueryUrl {
  /**
   * {@code $with} bodies inside each other. Every level repeats the insights of those below it, so
   * the work grows with the cube of the depth, and each level takes stack.
   */
  private static final int MAX_WITH_DEPTH = 32;

  private QueryUrl() {}

  /**
   * Parses a query string, without its {@code ?}.
   *
   * @return {@code {filter, controls, insights}}: the {@link Filters filter}, the controls by name
   *     ({@code $select}, {@code $sort}, {@code $limit}, …), and the {@link Insights}
   * @throws QuerySyntaxException when it cannot be read
   */
  public static Map<String, Object> parseUrl(String query) {
    return query(query, 0);
  }

  /**
   * The segments between the top-level {@code &} of a query string, as {@link #parseUrl} reads it:
   * not inside parentheses or a quoted value. They are not decoded, and empty ones are kept.
   */
  public static List<String> splitUrlSegments(String query) {
    return UrlText.split(query, '&');
  }

  /**
   * {@code depth}: how many {@code $with} bodies the text is inside of. A body was decoded with its
   * control, so what does not decode a second time is kept as it is.
   */
  private static Map<String, Object> query(String text, int depth) {
    List<String> controlParts = new ArrayList<>();
    List<String> filterParts = new ArrayList<>();
    for (String segment : splitUrlSegments(text)) {
      String part = depth > 0 ? UrlText.decodeLenient(segment) : UrlText.decode(segment);
      if (isControl(part)) {
        controlParts.add(part);
      } else if (!part.isEmpty()) {
        filterParts.add(part);
      }
    }
    Map<String, Object> controls = controls(controlParts, depth);
    Map<String, Object> filter =
        filterParts.isEmpty()
            ? new LinkedHashMap<>()
            : FilterParser.parse(String.join("&", filterParts));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("filter", filter);
    out.put("controls", controls);
    out.put("insights", Insights.compute(filter, controls));
    return out;
  }

  /** Whether a segment is a control. ({@code $exists=…} is a filter.) */
  private static boolean isControl(String part) {
    return part.length() > 1
        && part.charAt(0) == '$'
        && (Values.word(part.charAt(1)) || part.charAt(1) == '!')
        && !part.startsWith("$exists=")
        && !part.startsWith("$!exists=");
  }

  // ── Controls ──────────────────────────────────────────────────────────────

  private static Map<String, Object> controls(List<String> parts, int depth) {
    Map<String, Object> controls = new LinkedHashMap<>();
    Set<String> relations = new HashSet<>();
    for (String part : parts) {
      int eq = part.indexOf('=');
      String key = eq < 0 ? part : part.substring(0, eq);
      String value = eq < 0 ? "" : part.substring(eq + 1);
      switch (key) {
        case "$from" -> {
          if (depth > 0) {
            throw new QuerySyntaxException(
                "$from is only valid at the top level of a query, not inside a $with relation");
          }
          if (controls.containsKey("$from")) {
            throw new QuerySyntaxException(
                "Duplicate $from: a two-level aggregate has one inner level");
          }
          controls.put("$from", from(value));
        }
        case "$with" -> {
          if (!value.isEmpty()) {
            with(list(controls, "$with"), relations, value, depth);
          }
        }
        case "$select" -> select(controls, value);
        case "$rowOrder" -> order(controls, key, "$rowOrder", value);
        case "$sort", "$order" -> order(controls, key, "$sort", value);
        case "$nulls" ->
            throw new QuerySyntaxException(
                "$nulls is not a URL control: write the null placement as a suffix on the order key"
                    + " ($sort=-amount:last)");
        case "$groupBy" -> {
          if (!value.isEmpty()) {
            List<Object> fields = list(controls, "$groupBy");
            for (String field : value.split(",")) {
              if (!field.isEmpty()) {
                fields.add(field);
              }
            }
          }
        }
        case "$having" -> {
          if (!value.isEmpty()) {
            Map<String, Object> having = FilterParser.parse(value);
            Object known = controls.get("$having");
            controls.put(
                "$having",
                known == null
                    ? having
                    : Values.entry("$and", new ArrayList<>(List.of(known, having))));
          }
        }
        case "$limit", "$top" -> controls.put("$limit", Values.toNumber(value));
        case "$skip" -> controls.put("$skip", Values.toNumber(value));
        case "$count" -> controls.put("$count", true);
        default -> controls.put(key, value);
      }
    }
    return controls;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Map<String, Object> controls, String key) {
    return (List<Object>) controls.computeIfAbsent(key, k -> new ArrayList<>());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Map<String, Object> controls, String key) {
    return (Map<String, Object>) controls.computeIfAbsent(key, k -> new LinkedHashMap<>());
  }

  /** The body of {@code $from=(…)}: the grouping whose rows the query aggregates again. */
  private static Map<String, Object> from(String value) {
    if (!value.startsWith("(") || UrlText.closeParen(value, 0, true) != value.length() - 1) {
      throw new QuerySyntaxException(
          "Malformed $from: expected $from=( $groupBy=…&$select=… )");
    }
    List<String> parts = new ArrayList<>();
    for (String segment : splitUrlSegments(value.substring(1, value.length() - 1))) {
      String part = UrlText.decodeLenient(segment);
      if (part.isEmpty()) {
        continue;
      }
      if (!isControl(part)) {
        throw new QuerySyntaxException(
            "Filter terms are not allowed inside $from (\"" + part
                + "\") — put the filter on the query itself; it applies to the rows $from groups");
      }
      int eq = part.indexOf('=');
      String key = eq < 0 ? part : part.substring(0, eq);
      if (key.equals("$from")) {
        throw new QuerySyntaxException(
            "A $from cannot have its own $from — a query has two levels at most");
      }
      if (!Aggregates.NESTED_STAGE_CONTROLS.contains(key)) {
        throw new QuerySyntaxException(
            key + " is not allowed inside $from — use $groupBy, $select, $rowOrder, $having or"
                + " $nulls");
      }
      parts.add(part);
    }
    return controls(parts, 0);
  }

  /** {@code posts,author($select=name)}. The first of a repeated name counts. */
  private static void with(List<Object> out, Set<String> seen, String value, int depth) {
    for (String item : UrlText.split(value, ',')) {
      int open = item.indexOf('(');
      String name = open < 0 ? item : item.substring(0, open);
      if (name.isEmpty()) {
        continue;
      }
      Map<String, Object> relation = Values.entry("name", name);
      relation.put("filter", new LinkedHashMap<>());
      relation.put("controls", new LinkedHashMap<>());
      if (open >= 0) {
        if (depth >= MAX_WITH_DEPTH) {
          throw new QuerySyntaxException(
              "$with nested deeper than " + MAX_WITH_DEPTH + " levels");
        }
        if (UrlText.closeParen(item, open, true) != item.length() - 1) {
          throw new QuerySyntaxException(
              "Malformed $with relation \"" + item + "\": expected one closed body, " + name
                  + "( … )");
        }
        String body = item.substring(open + 1, item.length() - 1);
        if (!body.isEmpty()) {
          relation.putAll(query(body, depth + 1));
          if (((Insights) relation.get("insights")).isEmpty()) {
            relation.remove("insights");
          }
        }
      }
      if (seen.add(name)) {
        out.add(relation);
      }
    }
  }

  /** {@code [-]field[:first|:last],…} */
  private static void order(
      Map<String, Object> controls, String key, String target, String value) {
    Map<String, Object> order = object(controls, target);
    for (String item : value.split(",")) {
      if (item.isEmpty()) {
        continue;
      }
      int colon = item.lastIndexOf(':');
      String term = colon < 0 ? item : item.substring(0, colon);
      boolean descending = term.startsWith("-");
      String field = FilterParser.checkFieldName(descending ? term.substring(1) : term);
      order.put(field, descending ? -1L : 1L);
      if (colon >= 0) {
        nulls(controls, key, item, field, item.substring(colon + 1));
      }
    }
  }

  private static void nulls(
      Map<String, Object> controls, String key, String item, String field, String placement) {
    String malformed = "Malformed " + key + " item \"" + item + "\": ";
    if (field.isEmpty()) {
      throw new QuerySyntaxException(malformed + "missing field");
    }
    if (!Aggregates.isNullsPlacement(placement)) {
      throw new QuerySyntaxException(
          malformed + "null placement must be \"first\" or \"last\"");
    }
    Object known = object(controls, "$nulls").put(field, placement);
    if (known != null && !known.equals(placement)) {
      throw new QuerySyntaxException(
          "Conflicting null placement for \"" + field + "\": \"" + known + "\" and \"" + placement
              + "\"");
    }
  }

  // ── $select ───────────────────────────────────────────────────────────────

  /** A list of fields and computed entries, or, for {@code -field} items, an object of 0 and 1. */
  private static void select(Map<String, Object> controls, String value) {
    List<String> items = UrlText.split(value, ',');
    if (items.stream().allMatch(String::isEmpty)) {
      // ($select= names nothing: as if it were not there)
      return;
    }
    boolean computes = items.stream().anyMatch(QueryUrl::isCall);
    boolean lists = computes || items.stream().noneMatch(item -> item.startsWith("-"));
    Object known = controls.get("$select");
    if (known != null && known instanceof List != lists) {
      throw new QuerySyntaxException(
          "$select either lists fields or excludes some (-field), not both");
    }
    for (String item : items) {
      if (item.isEmpty()) {
        continue;
      }
      if (lists) {
        list(controls, "$select").add(isCall(item) ? call(item) : item);
      } else if (item.startsWith("-")) {
        object(controls, "$select").put(FilterParser.checkFieldName(item.substring(1)), 0L);
      } else {
        object(controls, "$select").put(FilterParser.checkFieldName(item), 1L);
      }
    }
  }

  /** Whether an item starts with {@code name(}. */
  private static boolean isCall(String item) {
    int open = item.indexOf('(');
    return open > 0 && Values.isWord(item.substring(0, open));
  }

  private static QuerySyntaxException malformed(String item, String why) {
    return new QuerySyntaxException("Malformed $select item \"" + item + "\": " + why);
  }

  /**
   * {@code fn(field)[:alias]}, {@code fn(<expression>):alias} or {@code expr(<expression>):alias},
   * the aggregates with an optional condition, {@code count(*|status=open):n}. No expression holds a
   * {@code |}, so the first one starts the condition.
   */
  private static Map<String, Object> call(String item) {
    if (item.startsWith("bucket(")) {
      return bucket(item);
    }
    int open = item.indexOf('(');
    int close = UrlText.closeParen(item, open, true);
    if (close == UrlText.UNBALANCED) {
      throw malformed(item, "missing \")\"");
    }
    String fn = item.substring(0, open);
    String arg = item.substring(open + 1, close);
    String rest = item.substring(close + 1);
    int bar = arg.indexOf('|');
    String head = bar < 0 ? arg : arg.substring(0, bar);
    Map<String, Object> where = bar < 0 ? null : where(item, arg.substring(bar + 1));
    Map<String, Object> out =
        fn.equals("expr") || !isFieldList(head)
            ? expression(item, fn, head, rest, where != null)
            : aggregate(item, fn, head, rest, where != null);
    if (where != null) {
      out.put("$where", where);
    }
    return out;
  }

  private static Map<String, Object> where(String item, String text) {
    if (text.isEmpty()) {
      throw malformed(item, "empty condition after \"|\"");
    }
    try {
      return FilterParser.parse(text);
    } catch (QuerySyntaxException e) {
      throw malformed(item, "condition: " + e.getMessage());
    }
  }

  /** {@code *}, a field, or several of them. */
  private static boolean isFieldList(String text) {
    for (String field : text.split(",", -1)) {
      if (!field.equals("*") && !Values.isPath(field)) {
        return false;
      }
    }
    return true;
  }

  /** The alias of {@code :alias}, or null when the text is anything else. */
  private static String alias(String rest) {
    return rest.startsWith(":") && Values.isPath(rest.substring(1)) ? rest.substring(1) : null;
  }

  private static Map<String, Object> aggregate(
      String item, String fn, String head, String rest, boolean conditional) {
    String alias = alias(rest);
    if (alias == null && !rest.isEmpty()) {
      throw malformed(item, "invalid alias");
    }
    if (alias == null && conditional) {
      throw malformed(item, "a conditional aggregate needs an :alias");
    }
    String[] fields = head.split(",");
    if (fields.length > 1 && !fn.equals("countDistinct")) {
      throw malformed(item, "only countDistinct takes several fields");
    }
    Map<String, Object> out = Values.entry("$fn", fn);
    out.put("$field", fields.length == 1 ? head : new ArrayList<Object>(List.of(fields)));
    out.put("$as", alias == null ? Aggregates.resolveAlias(out) : alias);
    return out;
  }

  private static Map<String, Object> expression(
      String item, String fn, String text, String rest, boolean conditional) {
    boolean known = Aggregates.EXPR_AGGREGATE_FNS.contains(fn);
    if (conditional && !known) {
      throw malformed(
          item,
          "a condition applies to aggregates only — put it on the aggregates the expression reads");
    }
    if (!known && !fn.equals("expr")) {
      throw malformed(
          item,
          "unknown function \"" + fn + "\" — use "
              + String.join("/", Aggregates.EXPR_AGGREGATE_FNS) + " or expr(<arith>)");
    }
    String alias = alias(rest);
    if (alias == null) {
      throw malformed(item, "expected :alias after the expression");
    }
    Object expr;
    try {
      expr = Arith.parseArith(text);
    } catch (QuerySyntaxException e) {
      throw malformed(item, e.getMessage());
    }
    Map<String, Object> out = new LinkedHashMap<>();
    if (known) {
      out.put("$fn", fn);
    }
    out.put("$expr", expr);
    out.put("$as", alias);
    return out;
  }

  /** {@code bucket(field,unit[,[tz][,weekStart]])[:alias]}. Checks the syntax only. */
  private static Map<String, Object> bucket(String item) {
    int open = item.indexOf('(');
    int close = UrlText.closeParen(item, open, false);
    if (close > 0 && item.substring(open, close).contains("|")) {
      throw malformed(item, "a condition applies to aggregates only");
    }
    if (close == UrlText.NESTED_PAREN) {
      throw badBucket(item, "unexpected \"(\"");
    }
    if (close == UrlText.UNBALANCED) {
      throw badBucket(item, "missing \")\"");
    }
    List<String> args = UrlText.split(item.substring(open + 1, close), ',');
    if (args.size() < 2) {
      throw badBucket(item, "expected bucket(field,unit[,tz][,weekStart])");
    }
    if (args.size() > 4) {
      throw badBucket(item, "too many arguments");
    }
    if (!Values.isPath(args.get(0))) {
      throw badBucket(item, "missing or invalid field");
    }
    if (!Values.isWord(args.get(1))) {
      throw badBucket(item, "missing or invalid unit");
    }
    Map<String, Object> out = Values.entry("$bucket", args.get(1));
    out.put("$field", args.get(0));
    String tz = args.size() > 2 ? args.get(2) : "";
    if (!tz.isEmpty()) {
      if (tz.charAt(0) == '\'' && UrlText.closingQuote(tz, 0) == tz.length() - 1) {
        out.put("$tz", UrlText.unescape(tz));
      } else if (CalendarBuckets.isTimeZoneName(tz)) {
        out.put("$tz", tz);
      } else {
        throw badBucket(item, "invalid time zone (quote it or use [A-Za-z0-9_+-/])");
      }
    }
    if (args.size() > 3) {
      if (!Values.isWord(args.get(3))) {
        throw badBucket(item, "missing or invalid week start");
      }
      out.put("$weekStart", args.get(3));
    }
    String rest = item.substring(close + 1);
    String alias = alias(rest);
    if (alias == null && !rest.isEmpty()) {
      throw badBucket(item, "invalid alias");
    }
    out.put("$as", alias == null ? Aggregates.resolveAlias(out) : alias);
    return out;
  }

  private static QuerySyntaxException badBucket(String item, String why) {
    return new QuerySyntaxException("Malformed bucket \"" + item + "\": " + why);
  }
}
