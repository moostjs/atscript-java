package dev.atscript.query;

import dev.atscript.Undefined;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Checks and normalizes the computed {@code $select} entries of one level of a query. */
final class SelectResolver {
  /** The start of the names an engine gives its own columns. */
  private static final String RESERVED_ALIAS_PREFIX = "__as_";

  /** The longest chain of expressions reading each other; no consumer evaluates more. */
  private static final int MAX_EXPR_CHAIN = 1024;

  private static final String COLLISION = "AGG_ALIAS_COLLISION";

  /** A valid computed column. {@code shadows}: no field of the table may have its name. */
  private record Column(Object alias, boolean shadows) {}

  private final Map<String, ?> controls;
  private final ResolveOptions options;

  /** Whether repeated aliases are reported here. */
  private final boolean duplicates;

  private final List<?> groupBy;
  private final Set<Object> groupKeys = new HashSet<>();
  private final List<Map<String, Object>> issues = new ArrayList<>();
  private final List<Map<String, Object>> buckets = new ArrayList<>();
  private List<Map<String, Object>> exprs = new ArrayList<>();
  private boolean usesRowFn;
  private boolean usesBucket;
  private boolean usesExpr;

  // Aliases are kept as Values.setKey(): a malformed one may be any value.
  private final Set<String> fields = new HashSet<>();
  private final Map<Object, Integer> aliasCount = new HashMap<>();
  private final Set<Object> bucketAliases = new HashSet<>();
  private final Set<Object> numericAliases = new HashSet<>();
  private final Set<Object> exprAliases = new HashSet<>();
  private final Set<Object> listAliases = new HashSet<>();
  private final Set<Object> defaultAliases = new HashSet<>();
  private final Map<Object, Column> columns = new LinkedHashMap<>();
  private final List<Map<String, Object>> rowExprs = new ArrayList<>();
  private final List<Map<String, Object>> groupExprs = new ArrayList<>();

  SelectResolver(Map<String, ?> controls, ResolveOptions options, boolean duplicates) {
    this.controls = controls;
    this.options = options;
    this.duplicates = duplicates;
    this.groupBy = Values.list(controls.get("$groupBy"));
    groupBy.forEach(key -> groupKeys.add(Values.setKey(key)));
  }

  Map<String, Object> resolve() {
    if (controls.get("$select") instanceof List<?> select) {
      for (int i = 0; i < select.size(); i++) {
        entry(select.get(i), i);
      }
      boolean aggregate = options.aggregate == null ? !groupBy.isEmpty() : options.aggregate;
      if (usesBucket && !aggregate) {
        issue("$select", "Calendar buckets are only valid in grouped queries");
      }
      if ((usesExpr || usesRowFn) && !aggregate) {
        issue("$select", "Expressions and first()/last() are only valid in grouped queries");
      }
      columns.forEach(this::collision);
      for (Map<String, Object> bucket : buckets) {
        Object alias = bucket.get("alias");
        if (aggregate && !groupKeys.contains(alias)) {
          issue("$select", "Bucket \"" + alias + "\" in $select must also appear in $groupBy");
        }
      }
      expressions();
    }
    for (int i = 0; i < groupBy.size(); i++) {
      if (!(groupBy.get(i) instanceof String)) {
        issue(
            "$groupBy",
            "Unsupported $groupBy entry at index " + i
                + " — expected a field name or bucket alias");
      }
    }
    List<Map<String, Object>> rowOrder = rowOrder();

    Map<String, Object> out = Values.entry("ok", issues.isEmpty());
    if (!issues.isEmpty()) {
      out.put("issues", issues);
      return out;
    }
    out.put("buckets", buckets);
    out.put("exprs", exprs);
    if (rowOrder != null) {
      out.put("rowOrder", rowOrder);
    }
    return out;
  }

  private void issue(String path, String message) {
    issues.add(Aggregates.issue(path, message, null));
  }

  // ── Entries ───────────────────────────────────────────────────────────────

  private void entry(Object item, int index) {
    if (item instanceof String field) {
      fields.add(field);
      return;
    }
    Map<String, Object> entry = Values.object(item);
    if (entry != null && entry.containsKey("$field") && entry.containsKey("$expr")) {
      issue(
          "$select",
          "$select entry at index " + index + " has both $field and $expr — use one");
      return;
    }
    if (!Aggregates.isComputed(item)) {
      issue("$select", "Unsupported $select entry at index " + index);
      return;
    }
    Object alias = Aggregates.alias(entry);
    if (alias instanceof String name && name.startsWith(RESERVED_ALIAS_PREFIX)) {
      issue(
          "$select",
          "Alias \"" + name + "\" is reserved — aliases must not start with \""
              + RESERVED_ALIAS_PREFIX + "\"");
      return;
    }
    Object key = Values.setKey(alias);
    aliasCount.merge(key, 1, Integer::sum);
    if (!Values.truthy(Values.get(entry, "$as"))) {
      defaultAliases.add(key);
    }
    boolean bucket = Aggregates.isBucketExpr(entry);
    Object where = Values.get(entry, "$where");
    if ((bucket || Aggregates.isSelectArithExpr(entry)) && Values.defined(where)) {
      String what =
          bucket
              ? "a calendar bucket"
              : "the group-level expression \"" + JsValues.string(Values.get(entry, "$as")) + "\"";
      issue("$select", "$where applies to aggregates only, not to " + what);
    }
    if (bucket) {
      bucket(entry);
    } else if (Aggregates.isAggregateExpr(entry)) {
      aggregate(entry, alias, key);
    } else {
      expression(entry, where);
    }
  }

  private void column(Object alias, boolean shadows) {
    columns.merge(
        Values.setKey(alias),
        new Column(alias, shadows),
        (old, now) -> old.shadows ? old : now);
  }

  private void bucket(Map<String, Object> entry) {
    usesBucket = true;
    String unit = (String) entry.get("$bucket");
    String field = (String) entry.get("$field");
    if (!CalendarBuckets.BUCKET_UNITS.contains(unit)) {
      issue(
          "$select",
          "Unknown bucket unit \"" + unit + "\" — use "
              + Aggregates.orList(CalendarBuckets.BUCKET_UNITS));
      return;
    }
    if (field.isEmpty()) {
      issue("$select", "Bucket needs a $field");
      return;
    }
    Object tz = Values.get(entry, "$tz");
    if (Values.defined(tz)) {
      Map<String, Object> zone = CalendarBuckets.checkTimeZone(tz);
      if (zone.get("message") instanceof String message) {
        issue("$select", message);
        return;
      }
      tz = zone.get("tz");
    } else {
      tz = "UTC";
    }
    Object weekStart = Values.get(entry, "$weekStart");
    if (Values.defined(weekStart)) {
      if (weekStart == null || !CalendarBuckets.WEEK_STARTS.contains(weekStart)) {
        issue(
            "$select",
            "Unknown week start \"" + JsValues.string(weekStart) + "\" — use "
                + Aggregates.orList(CalendarBuckets.WEEK_STARTS));
        return;
      }
      if (!unit.equals("week")) {
        issue("$select", "$weekStart is only valid with unit \"week\", not \"" + unit + "\"");
        return;
      }
    } else {
      weekStart = "mon";
    }
    // (an empty $as is refused, though it reads as none elsewhere)
    Object as = Values.get(entry, "$as");
    Object alias = Values.defined(as) ? as : Aggregates.alias(entry);
    if (!(alias instanceof String name) || !Values.isIdentifier(name)) {
      issue(
          "$select",
          Values.defined(as)
              ? invalidAlias(as)
              : "Bucket over \"" + field + "\" needs an explicit $as");
      return;
    }
    Map<String, Object> out = Values.entry("alias", alias);
    out.put("field", field);
    out.put("unit", unit);
    out.put("tz", tz);
    out.put("weekStart", weekStart);
    out.put("weekStartIso", CalendarBuckets.WEEK_STARTS.indexOf(weekStart) + 1);
    buckets.add(out);
    bucketAliases.add(alias);
    column(alias, true);
  }

  private static String invalidAlias(Object alias) {
    return "Invalid alias \"" + JsValues.string(alias)
        + "\" — use letters, digits and underscores, not starting with a digit";
  }

  private void aggregate(Map<String, Object> entry, Object alias, Object key) {
    if (Aggregates.ROW_ORDER_FNS.contains(entry.get("$fn"))) {
      usesRowFn = true;
    }
    String problem = Aggregates.aggregateProblem(entry, options.fns);
    if (problem != null) {
      issue("$select", problem);
    } else {
      boolean list = entry.get("$field") instanceof List;
      if (list) {
        listAliases.add(key);
      }
      column(alias, list);
    }
    numericAliases.add(key);
  }

  private void expression(Map<String, Object> entry, Object where) {
    usesExpr = true;
    Object as = Values.get(entry, "$as");
    String alias = as instanceof String name && Values.isIdentifier(name) ? name : null;
    if (alias == null) {
      issue(
          "$select",
          Values.defined(as) ? invalidAlias(as) : "An expression needs an explicit $as");
    }
    String fn = (String) entry.get("$fn");
    boolean known = fn == null || Aggregates.EXPR_AGGREGATE_FNS.contains(fn);
    if (!known) {
      issue(
          "$select",
          "Aggregate \"" + fn + "\" takes a field, not an expression — use "
              + Aggregates.orList(Aggregates.EXPR_AGGREGATE_FNS));
    }
    Object expr = entry.get("$expr");
    List<Map<String, Object>> problems = Arith.validateArith(expr);
    issues.addAll(problems);
    if (fn != null && Values.defined(where)) {
      String problem = Aggregates.whereProblem(where);
      if (problem != null) {
        issue("$select", problem);
      }
    }
    if (alias == null) {
      return;
    }
    numericAliases.add(alias);
    exprAliases.add(alias);
    column(alias, true);
    if (problems.isEmpty() && known) {
      Map<String, Object> out = Values.entry("alias", alias);
      out.put("expr", expr);
      out.put("names", Arith.arithNames(expr));
      out.put("level", fn == null ? "group" : "row");
      if (fn != null) {
        out.put("fn", fn);
      }
      (fn == null ? groupExprs : rowExprs).add(out);
    }
  }

  // ── Rules over the whole $select ──────────────────────────────────────────

  private boolean isField(Object alias) {
    Predicate<String> isField = options.isField == null ? fields::contains : options.isField;
    return alias instanceof String name && isField.test(name);
  }

  /** One value per name in a result row. Reported once per alias. */
  private void collision(Object key, Column column) {
    String name = JsValues.string(column.alias);
    String path = "$select";
    String message;
    if ((column.shadows && isField(column.alias)) || (duplicates && fields.contains(key))) {
      message = "Alias \"" + name + "\" collides with field \"" + name + "\"";
    } else if (!duplicates) {
      return;
    } else if (groupKeys.contains(key)
        && !bucketAliases.contains(key)
        && !exprAliases.contains(key)) {
      path = "$groupBy";
      message =
          "Cannot group by an aggregate alias \"" + name
              + "\" — a $groupBy key and a $select alias need their own names";
    } else if (aliasCount.getOrDefault(key, 0) > 1) {
      String hint =
          listAliases.contains(key)
              ? " — name the countDistinct over several fields with $as"
              : defaultAliases.contains(key) ? " — name one with $as" : "";
      message = "Duplicate alias \"" + name + "\"" + hint;
    } else {
      return;
    }
    issues.add(Aggregates.issue(path, message, COLLISION));
  }

  /** The operands and the order of the expressions, and no grouping by one. */
  private void expressions() {
    if (exprAliases.isEmpty()) {
      return;
    }
    Map<String, List<String>> reads = new HashMap<>();
    for (Map<String, Object> group : groupExprs) {
      String alias = (String) group.get("alias");
      List<String> edges = new ArrayList<>();
      for (Object item : (List<?>) group.get("names")) {
        String name = (String) item;
        if (numericAliases.contains(name)) {
          edges.add(name);
        } else if (bucketAliases.contains(name)) {
          issue(
              "$select",
              "Bucket \"" + name + "\" is a text label and cannot be used in arithmetic");
        } else if (!groupKeys.contains(name)) {
          issue(
              "$select",
              "Expression \"" + alias + "\" references \"" + name
                  + "\" — name an aggregate alias or a $groupBy field");
        }
      }
      reads.put(alias, edges);
    }
    List<Map<String, Object>> ordered = ordered(reads);
    for (Object key : groupBy) {
      if (key instanceof String && exprAliases.contains(key)) {
        issues.add(
            Aggregates.issue(
                "$groupBy", "Cannot group by a computed expression \"" + key + "\"", COLLISION));
      }
    }
    exprs = new ArrayList<>(rowExprs);
    exprs.addAll(ordered);
  }

  /**
   * The group-level expressions, each after those it reads. Reports a cycle and a chain that is too
   * long, once each. Without recursion: a chain may be as long as the query.
   */
  private List<Map<String, Object>> ordered(Map<String, List<String>> reads) {
    List<Map<String, Object>> out = new ArrayList<>();
    Map<String, Map<String, Object>> byAlias = new LinkedHashMap<>();
    groupExprs.forEach(e -> byAlias.put((String) e.get("alias"), e));
    Map<String, Boolean> done = new HashMap<>();
    boolean cycleReported = false;
    boolean depthReported = false;
    for (String root : byAlias.keySet()) {
      if (done.containsKey(root)) {
        continue;
      }
      List<String> path = new ArrayList<>(List.of(root));
      // (the next expression to look at, for each on the path)
      List<Integer> next = new ArrayList<>(List.of(0));
      done.put(root, false);
      while (!path.isEmpty()) {
        int top = path.size() - 1;
        String alias = path.get(top);
        List<String> edges = reads.get(alias);
        int i = next.get(top);
        if (i >= edges.size()) {
          done.put(alias, true);
          out.add(byAlias.get(alias));
          path.remove(top);
          next.remove(top);
          continue;
        }
        next.set(top, i + 1);
        String read = edges.get(i);
        if (!byAlias.containsKey(read) || Boolean.TRUE.equals(done.get(read))) {
          continue;
        }
        if (done.containsKey(read)) {
          if (!cycleReported) {
            cycleReported = true;
            List<String> loop = new ArrayList<>(path.subList(path.indexOf(read), path.size()));
            loop.add(read);
            issue("$select", "Expression cycle: " + String.join(" → ", loop));
          }
          continue;
        }
        if (path.size() >= MAX_EXPR_CHAIN) {
          if (!depthReported) {
            depthReported = true;
            issue(
                "$select",
                "Expression chain is too deep (more than " + MAX_EXPR_CHAIN
                    + " expressions refer to each other)");
          }
          continue;
        }
        done.put(read, false);
        path.add(read);
        next.add(0);
      }
    }
    return out;
  }

  /** The keys of {@code $rowOrder}, or null when {@code first()} and {@code last()} are not used. */
  private List<Map<String, Object>> rowOrder() {
    Object raw = Values.get(controls, "$rowOrder");
    if (raw == Undefined.INSTANCE) {
      if (usesRowFn) {
        issue("$rowOrder", "$rowOrder is required when first() or last() is used");
      }
      return null;
    }
    if (!usesRowFn) {
      issue("$rowOrder", "$rowOrder orders rows for first()/last() only");
      return null;
    }
    Map<String, Object> order = Values.object(raw);
    if (order == null || order.isEmpty()) {
      issue("$rowOrder", "$rowOrder must be a non-empty object of field → 1 | -1");
      return null;
    }
    Object rawNulls = Values.get(controls, "$nulls");
    Map<String, Object> nulls = Values.object(rawNulls);
    if (nulls == null && Values.defined(rawNulls)) {
      issue("$nulls", "$nulls must be an object of field → 'first' | 'last'");
    }
    List<Map<String, Object>> keys = new ArrayList<>();
    for (String field : JsValues.keys(order)) {
      Object direction = order.get(field);
      if (!Values.is(direction, 1) && !Values.is(direction, -1)) {
        issue("$rowOrder", "$rowOrder \"" + field + "\" must be 1 or -1");
        continue;
      }
      Map<String, Object> key = Values.entry("field", field);
      key.put("desc", Values.is(direction, -1));
      Object placement = nulls == null ? Undefined.INSTANCE : Values.get(nulls, field);
      if (Aggregates.isNullsPlacement(placement)) {
        key.put("nulls", placement);
      } else if (Values.defined(placement)) {
        issue("$nulls", "$nulls \"" + field + "\" must be 'first' or 'last'");
      }
      keys.add(key);
    }
    return keys;
  }
}
