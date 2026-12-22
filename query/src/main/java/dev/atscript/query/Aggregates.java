package dev.atscript.query;

import dev.atscript.AtJson;
import dev.atscript.Undefined;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * The computed entries of a {@code $select}: aggregates ({@code {$fn, $field}}), aggregates over an
 * expression ({@code {$fn, $expr}}), expressions over a group ({@code {$expr}}) and calendar buckets
 * ({@code {$bucket, $field}}).
 */
public final class Aggregates {
  public static final List<String> AGGREGATE_FNS =
      List.of("sum", "count", "countDistinct", "avg", "min", "max", "first", "last");

  /** The functions that read one row of a group, and so need {@code $rowOrder}. */
  public static final List<String> ROW_ORDER_FNS = List.of("first", "last");

  /** The functions that accept an expression in place of a field. */
  public static final List<String> EXPR_AGGREGATE_FNS = List.of("sum", "avg", "min", "max");

  /** The functions that accept {@code *} as their field. */
  public static final List<String> STAR_AGGREGATE_FNS = List.of("count");

  /** The values of a {@code $nulls} entry. */
  public static final List<String> NULLS_PLACEMENTS = List.of("first", "last");

  /** The controls allowed inside {@code $from}. */
  public static final List<String> NESTED_STAGE_CONTROLS =
      List.of("$groupBy", "$select", "$having", "$rowOrder", "$nulls");

  private Aggregates() {}

  // ── Kinds of entries ──────────────────────────────────────────────────────

  public static boolean isNullsPlacement(Object value) {
    return "first".equals(value) || "last".equals(value);
  }

  public static boolean isAggregateFn(Object name) {
    return name instanceof String && AGGREGATE_FNS.contains(name);
  }

  /** An aggregate over a field or a list of fields. Only the shape is checked. */
  public static boolean isAggregateExpr(Object value) {
    Map<String, Object> entry = Values.object(value);
    if (entry == null || !(entry.get("$fn") instanceof String) || entry.containsKey("$bucket")) {
      return false;
    }
    Object field = entry.get("$field");
    return field instanceof String
        || (field instanceof List<?> list && list.stream().allMatch(String.class::isInstance));
  }

  /** An aggregate over an expression. */
  public static boolean isAggregateOfExpr(Object value) {
    Map<String, Object> entry = Values.object(value);
    return entry != null
        && entry.get("$fn") instanceof String
        && entry.containsKey("$expr")
        && !entry.containsKey("$field")
        && !entry.containsKey("$bucket");
  }

  /** An expression over the aggregates and keys of a group. */
  public static boolean isSelectArithExpr(Object value) {
    Map<String, Object> entry = Values.object(value);
    return entry != null
        && entry.containsKey("$expr")
        && !entry.containsKey("$fn")
        && !entry.containsKey("$field")
        && !entry.containsKey("$bucket");
  }

  /** A calendar bucket. Only the shape is checked. */
  public static boolean isBucketExpr(Object value) {
    Map<String, Object> entry = Values.object(value);
    return entry != null
        && entry.get("$bucket") instanceof String
        && entry.get("$field") instanceof String
        && !entry.containsKey("$fn");
  }

  static boolean isComputed(Object value) {
    return isBucketExpr(value)
        || isAggregateExpr(value)
        || isAggregateOfExpr(value)
        || isSelectArithExpr(value);
  }

  // ── Aliases ───────────────────────────────────────────────────────────────

  /**
   * The output name of a computed entry: its {@code $as}, else {@code sum_amount}, {@code
   * count_star}, {@code countDistinct_a_b}, {@code week_openedAt}; empty for an expression without
   * one.
   */
  public static String resolveAlias(Map<String, ?> entry) {
    return JsValues.string(alias(entry));
  }

  /** As {@link #resolveAlias}, but an {@code $as} that is no string is given as it is. */
  static Object alias(Map<String, ?> entry) {
    Object as = Values.get(entry, "$as");
    if (Values.truthy(as)) {
      return as;
    }
    Object field = Values.get(entry, "$field");
    if (field == Undefined.INSTANCE) {
      return "";
    }
    String head = JsValues.string(Values.get(entry, isBucketExpr(entry) ? "$bucket" : "$fn"));
    if (field instanceof List<?> list) {
      return head + "_" + String.join("_", list.stream().map(JsValues::string).toList());
    }
    return head + "_" + (field.equals("*") ? "star" : JsValues.string(field));
  }

  /** The fields an entry's {@code $field} names. */
  static List<?> fields(Object field) {
    return field instanceof List<?> list ? list : List.of(field);
  }

  /** The aliases of the entries with a {@code $field}, each with its fields. */
  static Map<String, List<?>> aliasSources(Object select, Predicate<Object> accept) {
    Map<String, List<?>> out = new HashMap<>();
    for (Object item : Values.list(select)) {
      Map<String, Object> entry = Values.object(item);
      if (accept.test(item)
          && entry.containsKey("$field")
          && alias(entry) instanceof String alias) {
        out.put(alias, fields(entry.get("$field")));
      }
    }
    return out;
  }

  /**
   * The distinct fields a query groups by: the alias of a calendar bucket gives the field it reads.
   * For checking {@code $groupBy} against a list of allowed fields.
   */
  public static List<String> groupByFields(Map<String, ?> controls) {
    if (controls == null) {
      return new ArrayList<>();
    }
    Map<String, List<?>> buckets =
        aliasSources(controls.get("$select"), Aggregates::isBucketExpr);
    Set<String> out = new LinkedHashSet<>();
    for (Object entry : Values.list(controls.get("$groupBy"))) {
      if (entry instanceof String name) {
        List<?> source = buckets.get(name);
        out.add(source == null ? name : (String) source.get(0));
      }
    }
    return new ArrayList<>(out);
  }

  // ── Checks ────────────────────────────────────────────────────────────────

  static Map<String, Object> issue(String path, String message, String code) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("path", path);
    out.put("message", message);
    if (code != null) {
      out.put("code", code);
    }
    return out;
  }

  /** {@code a, b or c} */
  static String orList(List<String> items) {
    int last = items.size() - 1;
    return last < 1
        ? String.join("", items)
        : String.join(", ", items.subList(0, last)) + " or " + items.get(last);
  }

  /**
   * Checks an aggregate as far as it can be without the table: the function is one of {@code fns}
   * (when not null), {@code *} and a list of fields go to functions that take them, and a {@code
   * $where} is a filter on an entry with an {@code $as}.
   *
   * @return {@code {ok: true}} or {@code {ok: false, message}}
   */
  public static Map<String, Object> validateAggregateExpr(Map<String, ?> entry, List<String> fns) {
    String message = aggregateProblem(entry, fns);
    Map<String, Object> out = Values.entry("ok", message == null);
    if (message != null) {
      out.put("message", message);
    }
    return out;
  }

  static String aggregateProblem(Map<String, ?> entry, List<String> fns) {
    Object rawFn = Values.get(entry, "$fn");
    String fn = JsValues.string(rawFn);
    if (fns != null && !(rawFn instanceof String && fns.contains(fn))) {
      return "Unknown aggregate function \"" + fn + "\" — use " + orList(fns);
    }
    Object field = entry.get("$field");
    if (field instanceof List<?> list) {
      String problem = fieldListProblem(fn, list);
      if (problem != null) {
        return problem;
      }
    } else if ("*".equals(field) && isAggregateFn(rawFn) && !STAR_AGGREGATE_FNS.contains(fn)) {
      return "Aggregate \"" + fn + "\" needs a field — only " + orList(STAR_AGGREGATE_FNS)
          + " accepts *";
    }
    Object where = Values.get(entry, "$where");
    if (where == Undefined.INSTANCE) {
      return null;
    }
    String shape = whereProblem(where);
    if (shape != null) {
      return shape;
    }
    return entry.get("$as") instanceof String as && !as.isEmpty()
        ? null
        : "A conditional aggregate ($where) needs an explicit $as";
  }

  private static String fieldListProblem(String fn, List<?> fields) {
    if (!fn.equals("countDistinct")) {
      return "Aggregate \"" + fn + "\" takes one field — only countDistinct takes a list of fields";
    }
    if (fields.isEmpty()) {
      return "countDistinct needs at least one field";
    }
    Set<Object> seen = new HashSet<>();
    for (Object field : fields) {
      if (!(field instanceof String) || field.equals("") || field.equals("*")) {
        return "countDistinct field list entries must be field names, not "
            + (field == Undefined.INSTANCE ? "undefined" : AtJson.write(field));
      }
      if (!seen.add(field)) {
        return "countDistinct lists \"" + field + "\" twice";
      }
    }
    return null;
  }

  /** The problem in the structure of a {@code $where}, or null. */
  static String whereProblem(Object where) {
    if (!Filters.isPlainObject(where)) {
      return "$where must be a filter object";
    }
    String shape = Filters.shapeProblem(where);
    return shape == null ? null : "Malformed $where: " + shape;
  }

  /**
   * Checks the computed entries of a {@code $select} with {@code $groupBy}, {@code $rowOrder} and
   * {@code $nulls}, as far as it can be without the table, and normalizes them. Rules that need the
   * table (numeric operands, a timestamp under a bucket) are the caller's.
   *
   * @return {@code {ok: true, buckets, exprs, rowOrder?}} or {@code {ok: false, issues}}:
   *     <ul>
   *       <li>{@code buckets}: {@code {alias, field, unit, tz, weekStart, weekStartIso}}, the zone
   *           in its canonical spelling;
   *       <li>{@code exprs}: {@code {alias, expr, names, level, fn?}}, level {@code row} first, then
   *           {@code group} with each expression after those it reads;
   *       <li>{@code rowOrder}: {@code {field, desc, nulls?}}, when {@code first()} or {@code
   *           last()} is used;
   *       <li>{@code issues}: {@code {path, message, code?}}.
   *     </ul>
   */
  public static Map<String, Object> resolveBuckets(
      Map<String, ?> controls, ResolveOptions options) {
    return new SelectResolver(controls == null ? Map.of() : controls, options, true).resolve();
  }

  /**
   * Checks a two-level aggregate ({@code $from}) and resolves both levels as {@link
   * #resolveBuckets} does. Check the capabilities of the inner fields before.
   *
   * @return {@code {ok: true, columns, inner, outer}}, with the inner columns as {@code {name,
   *     kind, numeric?}}, or {@code {ok: false, issues}}
   */
  public static Map<String, Object> resolveNested(Map<String, ?> controls, ResolveOptions options) {
    return new NestedResolver(controls == null ? Map.of() : controls, options).resolve();
  }
}
