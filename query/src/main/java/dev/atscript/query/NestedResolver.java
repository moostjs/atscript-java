package dev.atscript.query;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** Checks a two-level aggregate: the inner level ({@code $from}) and the outer one over its columns. */
final class NestedResolver {
  private static final String DEPTH = "AGG_NESTED_DEPTH";
  private static final String CONTROL = "AGG_NESTED_CONTROL";
  private static final String UNGROUPED = "AGG_NESTED_UNGROUPED";
  private static final String DUPLICATE_COLUMN = "AGG_NESTED_DUPLICATE_COLUMN";
  private static final String UNKNOWN_COLUMN = "AGG_NESTED_UNKNOWN_COLUMN";
  private static final String NOT_NUMERIC = "AGG_NESTED_NOT_NUMERIC";

  private final Map<String, ?> root;
  private final ResolveOptions options;
  private final List<Map<String, Object>> issues = new ArrayList<>();

  /** Controls reported here as no objects: the reports of the levels at these paths are dropped. */
  private final Set<String> notObjects = new HashSet<>();

  private Map<String, Object> stage;

  /** The inner columns by name, in order. (A malformed name may be any value: Values.setKey().) */
  private final Map<Object, Map<String, Object>> columns = new LinkedHashMap<>();

  private final Set<Object> results = new HashSet<>();

  NestedResolver(Map<String, ?> root, ResolveOptions options) {
    this.root = root;
    this.options = options;
  }

  Map<String, Object> resolve() {
    stage = Values.object(root.get("$from"));
    if (stage == null) {
      issue(
          "$from",
          "$from must be an object of " + Aggregates.orList(Aggregates.NESTED_STAGE_CONTROLS),
          CONTROL);
      return failed();
    }
    controls();
    ResolveOptions grouped = options.aggregate(true);
    Map<String, Object> inner = new SelectResolver(stage, grouped, false).resolve();
    levelIssues(inner, "$from.");
    innerColumns();
    outerReads();
    resultReads();
    Map<String, Object> outer =
        new SelectResolver(root, grouped.isField(columns::containsKey), false).resolve();
    levelIssues(outer, "");
    if (!issues.isEmpty() || !inner.get("ok").equals(true) || !outer.get("ok").equals(true)) {
      return failed();
    }
    inner.remove("ok");
    outer.remove("ok");
    Map<String, Object> out = Values.entry("ok", true);
    out.put("columns", new ArrayList<Object>(columns.values()));
    out.put("inner", inner);
    out.put("outer", outer);
    return out;
  }

  private Map<String, Object> failed() {
    Map<String, Object> out = Values.entry("ok", false);
    out.put("issues", issues);
    return out;
  }

  private void issue(String path, String message, String code) {
    issues.add(Aggregates.issue(path, message, code));
  }

  private void levelIssues(Map<String, Object> level, String prefix) {
    for (Object item : Values.list(level.get("issues"))) {
      Map<String, Object> issue = Values.object(item);
      String path = prefix + issue.get("path");
      if (!notObjects.contains(path)) {
        issue(path, (String) issue.get("message"), (String) issue.get("code"));
      }
    }
  }

  // ── Controls of both levels ───────────────────────────────────────────────

  private void controls() {
    for (String key : JsValues.keys(stage)) {
      if (!Values.defined(stage.get(key)) || Aggregates.NESTED_STAGE_CONTROLS.contains(key)) {
        continue;
      }
      if (key.equals("$from")) {
        issue(
            "$from.$from",
            "A $from cannot have its own $from — a query has two levels at most",
            DEPTH);
      } else {
        issue(
            "$from." + key,
            key + " is not valid inside $from — it takes "
                + Aggregates.orList(Aggregates.NESTED_STAGE_CONTROLS)
                + "; the query filter applies to the rows it groups",
            CONTROL);
      }
    }
    if (Values.defined(Values.get(root, "$with"))) {
      issue("$with", "$with is not valid in a two-level aggregate", CONTROL);
    }
    selectList("$from.$select", stage);
    selectList("$select", root);
    Object groupBy = Values.get(root, "$groupBy");
    if (Values.defined(groupBy) && !(groupBy instanceof List)) {
      issue(
          "$groupBy", "$groupBy must be a list of inner columns and outer bucket aliases", CONTROL);
    }
    object("", root, "$having");
    object("", root, "$sort");
    object("", root, "$rowOrder");
    object("", root, "$nulls");
    object("$from.", stage, "$having");
    object("$from.", stage, "$rowOrder");
    object("$from.", stage, "$nulls");
    nulls("$nulls", root, Values.object(root.get("$sort")), "$sort or $rowOrder");
    nulls("$from.$nulls", stage, null, "$rowOrder");
    if (Values.list(stage.get("$groupBy")).isEmpty()) {
      issue(
          "$from.$groupBy", "The inner level ($from) needs a non-empty $groupBy", UNGROUPED);
    }
  }

  private void selectList(String path, Map<String, ?> level) {
    Object select = Values.get(level, "$select");
    if (Values.defined(select) && !(select instanceof List)) {
      issue(
          path,
          path + " of a two-level aggregate must be a list of columns and computed entries",
          CONTROL);
    }
  }

  private void object(String prefix, Map<String, ?> level, String key) {
    Object value = Values.get(level, key);
    String path = prefix + key;
    if (!Values.defined(value)) {
      return;
    }
    if (!Filters.isPlainObject(value)) {
      notObjects.add(path);
      issue(path, path + " must be an object", CONTROL);
    } else if (key.equals("$having")) {
      String shape = Filters.shapeProblem(value);
      if (shape != null) {
        issue(path, "Malformed " + path + ": " + shape, CONTROL);
      }
    }
  }

  /** Every {@code $nulls} key must be ordered by. */
  private void nulls(String path, Map<String, ?> level, Map<String, Object> sort, String keyOf) {
    Map<String, Object> nulls = Values.object(level.get("$nulls"));
    if (nulls == null) {
      return;
    }
    Map<String, Object> rowOrder = Values.object(level.get("$rowOrder"));
    for (String key : JsValues.keys(nulls)) {
      Object placement = nulls.get(key);
      if (!Values.defined(placement)) {
        continue;
      }
      boolean inRowOrder = rowOrder != null && rowOrder.containsKey(key);
      if (!inRowOrder && (sort == null || !sort.containsKey(key))) {
        issue(
            path,
            path + " \"" + key + "\" names a key that is not ordered by — a $nulls key must be a "
                + keyOf + " key",
            CONTROL);
      } else if (!inRowOrder && !Aggregates.isNullsPlacement(placement)) {
        // (a placement of a $rowOrder key is checked with $rowOrder)
        issue(path, path + " \"" + key + "\" must be 'first' or 'last'", CONTROL);
      }
    }
  }

  // ── Columns of the inner level ────────────────────────────────────────────

  private void innerColumns() {
    List<Map<String, Object>> computed = new ArrayList<>();
    Set<Object> bucketAliases = new HashSet<>();
    for (Object item : Values.list(stage.get("$select"))) {
      Map<String, Object> entry = Values.object(item);
      if (Aggregates.isBucketExpr(entry)) {
        Object name = Aggregates.alias(entry);
        bucketAliases.add(Values.setKey(name));
        computed.add(column(name, "bucket", false));
      } else if (Aggregates.isAggregateExpr(entry)) {
        computed.add(column(Aggregates.alias(entry), "aggregate", numeric(entry)));
      } else if (Aggregates.isAggregateOfExpr(entry) || Aggregates.isSelectArithExpr(entry)) {
        if (entry.get("$as") instanceof String name) {
          computed.add(column(name, "expr", true));
        }
      }
    }
    Set<Object> reported = new HashSet<>();
    Set<String> keys = new HashSet<>();
    for (Object item : Values.list(stage.get("$groupBy"))) {
      if (item instanceof String key && !bucketAliases.contains(key) && keys.add(key)) {
        add(column(key, "key", isNumericField(key)), reported);
      }
    }
    computed.forEach(column -> add(column, reported));
  }

  private static Map<String, Object> column(Object name, String kind, Boolean numeric) {
    Map<String, Object> out = Values.entry("name", name);
    out.put("kind", kind);
    if (numeric != null) {
      out.put("numeric", numeric);
    }
    return out;
  }

  private void add(Map<String, Object> column, Set<Object> reported) {
    Object key = Values.setKey(column.get("name"));
    if (columns.putIfAbsent(key, column) != null && reported.add(key)) {
      issue(
          "$from.$select",
          "Inner column \"" + JsValues.string(column.get("name"))
              + "\" is defined twice — each $groupBy key and $select alias of $from needs its own"
              + " name",
          DUPLICATE_COLUMN);
    }
  }

  private Boolean isNumericField(String field) {
    Function<String, Boolean> known = options.isNumericField;
    return known == null ? null : known.apply(field);
  }

  /** Whether an aggregate gives numbers: counts do, the other known functions as their field does. */
  private Boolean numeric(Map<String, Object> entry) {
    Object fn = entry.get("$fn");
    if (fn.equals("count") || fn.equals("countDistinct")) {
      return true;
    }
    return Aggregates.isAggregateFn(fn) && entry.get("$field") instanceof String field
        ? isNumericField(field)
        : null;
  }

  // ── What the outer level reads ────────────────────────────────────────────

  private boolean known(String name) {
    return columns.containsKey(name);
  }

  private boolean notNumbers(String name) {
    return known(name) && Boolean.FALSE.equals(columns.get(name).get("numeric"));
  }

  private void unknownColumn(String path, String name) {
    List<String> names =
        columns.values().stream().map(column -> JsValues.string(column.get("name"))).toList();
    issue(
        path,
        "\"" + name + "\" is not a column of $from — the outer level reads only its columns ("
            + String.join(", ", names) + ")",
        UNKNOWN_COLUMN);
  }

  private void notNumeric(String path, String name, String what) {
    boolean bucket = columns.get(name).get("kind").equals("bucket");
    issue(
        path,
        what + " needs a numeric column — \"" + name + "\" "
            + (bucket ? "is a bucket label" : "does not hold numbers"),
        NOT_NUMERIC);
  }

  /** Reports a name that is no inner column; with {@code what}, one that holds no numbers too. */
  private void read(String path, String name, String what) {
    if (!known(name)) {
      unknownColumn(path, name);
    } else if (what != null && notNumbers(name)) {
      notNumeric(path, name, what);
    }
  }

  private void readWhere(Object where) {
    // (a malformed condition is reported by the level itself)
    if (!Values.defined(where) || Aggregates.whereProblem(where) != null) {
      return;
    }
    List<String> relations = new ArrayList<>();
    List<String> names = new ArrayList<>();
    Filters.eachField(where, (name, op) -> names.add(name), (name, op) -> relations.add(name));
    names.forEach(name -> read("$select", name, null));
    for (String name : relations) {
      if (known(name)) {
        issue(
            "$select",
            "\"" + name
                + "\" is a column of $from — relational predicates do not apply at the outer level",
            UNKNOWN_COLUMN);
      } else {
        unknownColumn("$select", name);
      }
    }
  }

  private void outerReads() {
    List<?> select = Values.list(root.get("$select"));
    Set<String> groupKeys = new LinkedHashSet<>();
    for (Object key : Values.list(root.get("$groupBy"))) {
      if (key instanceof String name) {
        groupKeys.add(name);
      }
    }
    Set<String> buckets = Aggregates.aliasSources(select, Aggregates::isBucketExpr).keySet();
    Set<Object> duplicates = new HashSet<>();
    for (String key : groupKeys) {
      if (!buckets.contains(key)) {
        read("$groupBy", key, null);
      }
      result(key, duplicates);
    }
    Set<Object> aliases = new HashSet<>();
    for (Object item : select) {
      if (item instanceof String name) {
        selected(name, groupKeys);
        continue;
      }
      Map<String, Object> entry = Values.object(item);
      computed(entry);
      if (Aggregates.isComputed(entry)) {
        Object alias = Aggregates.alias(entry);
        aliases.add(Values.setKey(alias));
        // (a grouped bucket is a result column already)
        if (!Aggregates.isBucketExpr(entry) || !groupKeys.contains(alias)) {
          result(alias, duplicates);
        }
      }
    }
    // (an expression may read an alias that is defined after it)
    for (Object item : select) {
      Map<String, Object> entry = Values.object(item);
      if (Aggregates.isSelectArithExpr(entry)
          && Arith.validateArith(entry.get("$expr")).isEmpty()) {
        for (String name : Arith.names(entry.get("$expr"))) {
          if (!aliases.contains(name) && notNumbers(name)) {
            String as = JsValues.string(Values.get(entry, "$as"));
            notNumeric("$select", name, "Expression \"" + as + "\"");
          }
        }
      }
    }
    Map<String, Object> rowOrder = Values.object(root.get("$rowOrder"));
    if (rowOrder != null) {
      JsValues.keys(rowOrder).forEach(key -> read("$rowOrder", key, null));
    }
  }

  private void selected(String name, Set<String> groupKeys) {
    if (!known(name)) {
      unknownColumn("$select", name);
    } else if (!groupKeys.contains(name)) {
      issue(
          "$select",
          "\"" + name
              + "\" is not an outer $groupBy key — the outer $select lists $groupBy keys and"
              + " aggregates",
          UNKNOWN_COLUMN);
    }
  }

  private void computed(Map<String, Object> entry) {
    if (Aggregates.isBucketExpr(entry)) {
      String field = (String) entry.get("$field");
      read("$select", field, "Bucket over \"" + field + "\"");
    } else if (Aggregates.isAggregateExpr(entry)) {
      Object fn = entry.get("$fn");
      String what = fn.equals("sum") || fn.equals("avg") ? fn + "()" : null;
      for (Object field : Aggregates.fields(entry.get("$field"))) {
        if (!field.equals("*")) {
          read("$select", (String) field, what);
        }
      }
      readWhere(Values.get(entry, "$where"));
    } else if (Aggregates.isAggregateOfExpr(entry)) {
      Object expr = entry.get("$expr");
      if (Arith.validateArith(expr).isEmpty()) {
        String what = entry.get("$fn") + "(<expression>)";
        Arith.names(expr).forEach(name -> read("$select", name, what));
      }
      readWhere(Values.get(entry, "$where"));
    }
  }

  private void result(Object name, Set<Object> duplicates) {
    Object key = Values.setKey(name);
    if (!results.add(key) && duplicates.add(key)) {
      issue(
          "$select",
          "Result column \"" + JsValues.string(name)
              + "\" is defined twice — each outer $groupBy key and $select alias needs its own"
              + " name",
          DUPLICATE_COLUMN);
    }
  }

  /** {@code $having} and {@code $sort} name columns of the result. */
  private void resultReads() {
    Object having = Values.get(root, "$having");
    if (Filters.shapeProblem(having) == null) {
      List<String> relations = new ArrayList<>();
      List<String> names = new ArrayList<>();
      Filters.eachField(having, (name, op) -> names.add(name), (name, op) -> relations.add(name));
      names.addAll(relations);
      names.forEach(name -> resultRead("$having", name));
    }
    Map<String, Object> sort = Values.object(root.get("$sort"));
    if (sort != null) {
      JsValues.keys(sort).forEach(key -> resultRead("$sort", key));
    }
  }

  private void resultRead(String path, String name) {
    if (!results.contains(name)) {
      issue(
          path,
          "\"" + name
              + "\" is not a column of the result — name an outer $groupBy key or $select alias",
          UNKNOWN_COLUMN);
    }
  }
}
