package dev.atscript.db;

import dev.atscript.db.FieldGate.At;
import dev.atscript.db.TextSearch.Search;
import dev.atscript.db.TotalsLevel.Source;
import dev.atscript.internal.JsValues;
import dev.atscript.query.Aggregates;
import dev.atscript.query.Arith;
import dev.atscript.query.Filters;
import dev.atscript.query.ResolveOptions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Answers queries for totals: {@code $groupBy}, functions in {@code $select}, and totals of totals
 * ({@code $from}).
 */
final class TotalsReader {
  private static final Set<String> CONTROLS =
      Set.of(
          "$groupBy", "$select", "$having", "$sort", "$nulls", "$rowOrder", "$skip", "$limit",
          "$count", "$search", "$index", "$from", "$with", "$actions");

  /** How large an expression may get, with those it reads written out in it; and all of a query. */
  /** The kinds of values that have a sum. */
  private static final Set<String> ADDED_UP = Set.of("number", "integer", "decimal", "long");

  private static final int MAX_NODES = 256;
  private static final int MAX_ALL_NODES = 1024;

  private final AtTable table;
  private final FieldGate gate;
  private final RowSource source;
  private final ResolveOptions options;

  TotalsReader(RowSource source) {
    this.table = source.table;
    this.gate = source.gate;
    this.source = source;
    this.options =
        ResolveOptions.DEFAULT.fns(FNS).isField(table::names);
  }

  static final List<String> FNS =
      List.of("sum", "count", "avg", "min", "max", "countDistinct", "first", "last");

  // ── What is asked ─────────────────────────────────────────────────────────

  private static boolean computes(Map<String, Object> controls) {
    return controls.containsKey("$from")
        || controls.get("$select") instanceof List<?> select
            && !select.stream().allMatch(String.class::isInstance);
  }

  /** Whether a query is for totals, not for rows. */
  static boolean asked(Map<String, Object> controls) {
    return computes(controls)
        || controls.get("$groupBy") instanceof List<?> keys && !keys.isEmpty();
  }

  /** Refuses what is wrong with the functions and groups of a request, also of one without any. */
  void check(Map<String, Object> controls) {
    if (asked(controls) || controls.containsKey("$rowOrder")) {
      resolve(controls);
    }
  }

  /** What a request for rows answers to a query for totals: what is wrong with it, if anything is. */
  void refuse(Map<String, Object> controls) {
    if (!computes(controls) && !controls.containsKey("$groupBy")) {
      check(controls);
      return;
    }
    resolve(controls);
    throw RequestException.invalidQuery(
        controls.containsKey("$groupBy") ? "$groupBy" : "$select",
        "Aggregate queries are only valid on /query");
  }

  /** The computed entries of the level that reads the table, checked as far as names go. */
  Map<String, Object> resolve(Map<String, Object> controls) {
    boolean nested = controls.containsKey("$from");
    if (nested) {
      nested(controls, options);
    }
    Map<String, Object> level = nested ? Values.object(controls.get("$from")) : controls;
    List<Map<String, Object>> issues = new ArrayList<>();
    for (Object item : list(level.get("$select"))) {
      if (item instanceof Map<?, ?> entry && "_id".equals(entry.get("$as"))) {
        issues.add(
            RequestException.entry(
                "$select",
                "Alias \"_id\" is reserved — pick another alias for this $select entry",
                null,
                null));
      }
    }
    Map<String, Object> out =
        Aggregates.resolveBuckets(level, nested || ungrouped(level) ? options.aggregate(true) : options);
    list(out.get("issues")).forEach(issue -> issues.add(Values.object(issue)));
    if (!issues.isEmpty()) {
      if (nested) {
        issues.replaceAll(
            issue -> {
              Map<String, Object> own = new LinkedHashMap<>(issue);
              own.put("path", "$from." + issue.get("path"));
              return own;
            });
      }
      throw RequestException.invalidQuery(issues);
    }
    return out;
  }

  /** Totals of all rows: a function, and no groups. */
  private static boolean ungrouped(Map<String, Object> controls) {
    return list(controls.get("$groupBy")).isEmpty()
        && list(controls.get("$select")).stream()
            .anyMatch(item -> Aggregates.isAggregateExpr(item) || Aggregates.isAggregateOfExpr(item));
  }

  private static Map<String, Object> nested(Map<String, Object> controls, ResolveOptions options) {
    Map<String, Object> out = Aggregates.resolveNested(controls, options);
    if (out.containsKey("issues")) {
      throw RequestException.invalidQuery(
          list(out.get("issues")).stream().map(Values::object).toList());
    }
    return out;
  }

  // ── Answer ────────────────────────────────────────────────────────────────

  /** The totals; with {@code $count} one row with their number. */
  List<Map<String, Object>> read(
      Map<String, Object> filter,
      Map<String, Object> controls,
      Map<String, Set<String>> insights,
      ReadRules rules) {
    boolean nested = controls.containsKey("$from");
    if (nested && !rules.nestedTotals()) {
      throw RequestException.badRequest(
          "$from",
          "Two-level aggregates ($from) are not supported on this endpoint",
          "AGG_NESTED_NOT_SUPPORTED",
          null);
    }
    if (!list(controls.get("$with")).isEmpty()) {
      throw RequestException.invalidQuery(
          "$with", "Cannot combine $with and $groupBy in the same query");
    }
    if (controls.containsKey("$vector")) {
      throw RequestException.invalidQuery(
          "$vector", "Cannot combine $vector and $groupBy in the same query");
    }
    Map<String, Object> resolved = resolve(controls);
    for (String control : controls.keySet()) {
      if (!CONTROLS.contains(control)) {
        throw RequestException.invalidQuery(
            control, "Unknown aggregate control \"" + control + "\"");
      }
    }
    TableReader.allow(QueryKind.QUERY, controls, rules);
    Map<String, Object> inner = nested ? Values.object(controls.get("$from")) : controls;
    if (nested) {
      TableReader.allow(QueryKind.NESTED, inner, rules);
    }
    gate.insights(insights, rules);
    fields(filter, inner, rules);
    table.search().check(controls, rules);
    ResolveOptions seen =
        options.isNumericField(
            name -> {
              AtColumn column = table.columns().get(name);
              return column == null || !table.visible(name, rules) ? null : (Boolean) column.number();
            });
    Map<String, Object> outer = null;
    if (nested) {
      outer = Values.object(nested(controls, seen).get("outer"));
      keys(controls, inner, rules);
    }

    inner = selected(inner, nested);
    if (nested) {
      selected(controls, false);
    } else {
      page(controls);
    }
    level(inner);
    Search search = table.search().of(source.database, filter, trimmed(controls), rules);
    boolean count = Boolean.TRUE.equals(controls.get("$count"));
    if (search.blank()) {
      return count ? List.of(Map.of("count", 0L)) : List.of();
    }
    source.values(filter);
    conditions(inner, source::values);
    expressions(inner, resolved);
    checkConditions("$having", inner.get("$having"));

    TotalsLevel level =
        new TotalsLevel(
            table.dialect()::alias,
            nested ? withKeys(inner) : inner,
            name -> table.columns().containsKey(name) ? Source.of(table.columns().get(name)) : null,
            resolved,
            this::nulls,
            this::nulls,
            table.columns(table.primaryKey()).stream().map(AtColumn::name).toList());
    values(level);
    level.buckets.values().forEach(bucket -> source.checkZone(bucket.zone()));
    Condition where = source.found(search, source.where(search.filter(), rules));
    if (!nested) {
      return answer(where, level, null, count, level.arithmetic());
    }
    return outer(controls, outer, where, level, count);
  }

  /** The totals of the rows another level gives. */
  private List<Map<String, Object>> outer(
      Map<String, Object> controls,
      Map<String, Object> resolved,
      Condition where,
      TotalsLevel inner,
      boolean count) {
    conditions(controls, filter -> {});
    page(controls);
    checkConditions("$having", controls.get("$having"));
    conditions(controls, filter -> check(filter, inner));
    for (Object raw : list(resolved.get("buckets"))) {
      String field = (String) Values.object(raw).get("field");
      AtColumn held = inner.result(field).held();
      if (held == null || !held.time()) {
        throw RequestException.invalidQuery(
            "$select",
            "Cannot bucket \"" + field + "\" — not a timestamp column of $from (a timestamp"
                + " $groupBy key, or the min / max / first / last of a timestamp field)");
      }
    }
    Map<String, Object> own = new HashMap<>(controls);
    if (list(own.get("$select")).isEmpty()) {
      own.put("$select", controls.get("$groupBy"));
    }
    TotalsLevel level =
        new TotalsLevel(
            table.dialect()::alias,
            own,
            inner::result,
            resolved,
            (name, asked) -> inner.result(name).field() ? nulls(name, asked) : asked,
            (name, asked) -> asked,
            // (one row for each group there: its keys tell them apart)
            inner.groupBy.stream().map(key -> inner.result(key).column().name()).toList());
    values(level);
    level.buckets.values().forEach(bucket -> source.checkZone(bucket.zone()));
    return answer(where, inner, level, count, inner.arithmetic() || level.arithmetic());
  }

  /** MongoDB keeps the time of a series as a date, which it does not add up. */
  private void checkSeriesTime(Map<String, Object> entry) {
    Object fn = entry.get("$fn");
    if ((fn.equals("sum") || fn.equals("avg"))
        && entry.get("$field") instanceof String time
        && table.columns().containsKey(time)
        && table.columns().get(time).series()) {
      throw refused(
          fn + "(\"" + time
              + "\") — the time of a @db.mongo.timeseries table has no sum or average; use"
              + " min, max, first, last or a calendar bucket");
    }
  }

  private List<Map<String, Object>> answer(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count, boolean arithmetic) {
    try {
      return source.totals(where, level, outer, count);
    } catch (RequestException e) {
      throw arithmetic && RequestException.OUT_OF_RANGE.equals(e.getMessage())
          ? refused("Arithmetic overflow")
          : e;
    }
  }

  private String nulls(String name, String asked) {
    AtColumn column = table.columns().get(name);
    return !Sorting.nullable(table, column)
        ? null
        : asked != null ? asked : (String) column.type().meta("db.sort.nulls");
  }

  /** The term without the spaces around it: here nothing is sorted by how well it is met. */
  private static Map<String, Object> trimmed(Map<String, Object> controls) {
    Map<String, Object> out = new HashMap<>();
    out.put("$index", controls.get("$index"));
    if (controls.get("$search") instanceof String term) {
      out.put("$search", SearchTerm.blank(term) ? term : Numbers.trim(term));
    }
    return out;
  }

  // ── Checks ────────────────────────────────────────────────────────────────

  /** Refuses fields the request may not use where it names them. */
  private void fields(Map<String, Object> filter, Map<String, Object> level, ReadRules rules) {
    List<?> select =
        level.get("$select") instanceof Map<?, ?> flags
            ? new ArrayList<>(flags.keySet())
            : list(level.get("$select"));
    Set<Object> aliases = new HashSet<>();
    Set<Object> buckets = new HashSet<>();
    List<String> plain = new ArrayList<>();
    List<String> totals = new ArrayList<>();
    List<String> times = new ArrayList<>();
    List<Map<String, Object>> filters = new ArrayList<>(List.of(filter));
    for (Object item : select) {
      if (item instanceof String name) {
        plain.add(name);
        continue;
      }
      Map<String, Object> entry = Values.object(item);
      aliases.add(Aggregates.resolveAlias(entry));
      if (Aggregates.isBucketExpr(entry)) {
        buckets.add(Aggregates.resolveAlias(entry));
        times.add((String) entry.get("$field"));
      } else {
        totals.addAll(named(entry));
        if (entry.get("$where") instanceof Map<?, ?>) {
          filters.add(Values.object(entry.get("$where")));
        }
      }
    }
    List<String> groups =
        list(level.get("$groupBy")).stream()
            .map(String.class::cast)
            .filter(key -> !buckets.contains(key))
            .toList();
    Set<String> sorted = new LinkedHashSet<>();
    for (String control : List.of("$sort", "$rowOrder", "$nulls")) {
      if (level.get(control) instanceof Map<?, ?> keys) {
        for (Object key : keys.keySet()) {
          if (control.equals("$rowOrder") || !aliases.contains(key)) {
            sorted.add((String) key);
          }
        }
      }
    }
    for (List<String> some : List.of(groups, totals, times, plain, List.copyOf(sorted))) {
      some.forEach(path -> gate.open(path, rules));
    }
    Map<String, Object> having = Values.object(level.get("$having"));
    filters.forEach(FieldGate::checkLogic);
    if (having != null) {
      FieldGate.checkLogic(having);
    }
    At at = At.root();
    filters.forEach(one -> gate.filter(one, at, rules));
    Selection.checkMixed(level.get("$select"));
    sorted.forEach(path -> gate.sort(path, rules));
    plain.forEach(path -> gate.column(path, rules));
    groups.forEach(path -> gate.group(path, rules));
    List<String> conditions = new ArrayList<>();
    FieldGate.eachField(having, (path, value) -> conditions.add(path));
    conditions.removeIf(aliases::contains);
    conditions.forEach(path -> gate.having(path, rules));
    totals.forEach(path -> gate.total(path, rules));
    times.forEach(path -> gate.bucket(path, rules));
    for (String path : conditions) {
      if (!groups.contains(path)) {
        throw RequestException.invalidQuery(
            path, "$having key \"" + path + "\" must be an aggregate alias or a $groupBy field");
      }
    }
    // (the number of groups has no order)
    if (level.get("$sort") instanceof Map<?, ?> keys && !Boolean.TRUE.equals(level.get("$count"))) {
      for (Object key : keys.keySet()) {
        if (!aliases.contains(key) && !groups.contains(key)) {
          throw RequestException.invalidQuery(
              (String) key,
              "$sort key \"" + key + "\" must be an aggregate alias or a $groupBy field");
        }
      }
    }
    for (List<String> some : List.of(groups, totals, times, plain, List.copyOf(sorted))) {
      some.forEach(path -> gate.whole(path, rules));
    }
  }

  /** The fields of the table a function reads. */
  private static List<String> named(Map<String, Object> entry) {
    if (Aggregates.isAggregateOfExpr(entry)) {
      return Arith.arithNames(entry.get("$expr"));
    }
    Object field = entry.get("$field");
    if (field instanceof List<?> several) {
      return several.stream().map(String.class::cast).toList();
    }
    return field == null || field.equals("*") ? List.of() : List.of((String) field);
  }

  /** A field of the table is no freer to filter and sort by for having been a group before. */
  private void keys(Map<String, Object> outer, Map<String, Object> inner, ReadRules rules) {
    Set<Object> own = new HashSet<>();
    for (Object item : list(inner.get("$select"))) {
      if (item instanceof Map) {
        own.add(Aggregates.resolveAlias(Values.object(item)));
      }
    }
    Set<Object> keys = new HashSet<>(list(inner.get("$groupBy")));
    keys.removeAll(own);
    Set<Object> aliases = new HashSet<>();
    for (Object item : list(outer.get("$select"))) {
      if (item instanceof Map) {
        aliases.add(Aggregates.resolveAlias(Values.object(item)));
        FieldGate.eachField(
            Values.object(item).get("$where"),
            (path, value) -> {
              if (keys.contains(path)) {
                gate.filter(java.util.Collections.singletonMap(path, value), At.root(), rules);
              }
            });
      }
    }
    for (String control : List.of("$sort", "$rowOrder")) {
      if (outer.get(control) instanceof Map<?, ?> order) {
        for (Object key : order.keySet()) {
          if (keys.contains(key) && (control.equals("$rowOrder") || !aliases.contains(key))) {
            gate.sort((String) key, rules);
          }
        }
      }
    }
  }

  /** The level with something selected: the fields it is grouped by when it says nothing. */
  private static Map<String, Object> selected(Map<String, Object> level, boolean inner) {
    Object select = level.get("$select");
    if (select != null && !(select instanceof List)) {
      throw RequestException.invalidQuery(
          "$select", "An aggregate lists what it selects — a field map is not supported");
    }
    if (!list(select).isEmpty()) {
      return level;
    }
    List<?> groupBy = list(level.get("$groupBy"));
    if (groupBy.isEmpty() && !inner && !Boolean.TRUE.equals(level.get("$count"))) {
      throw RequestException.invalidQuery(
          "$select", "An aggregate selects at least one field or function");
    }
    Map<String, Object> out = new LinkedHashMap<>(level);
    out.put("$select", groupBy);
    return out;
  }

  /** The inner level with all it is grouped by, which the outer one may read. */
  private static Map<String, Object> withKeys(Map<String, Object> level) {
    Set<Object> listed = new HashSet<>();
    for (Object item : list(level.get("$select"))) {
      listed.add(item instanceof Map ? Aggregates.resolveAlias(Values.object(item)) : item);
    }
    List<Object> select = new ArrayList<>(list(level.get("$groupBy")));
    select.removeIf(listed::contains);
    select.addAll(list(level.get("$select")));
    Map<String, Object> out = new LinkedHashMap<>(level);
    out.put("$select", select);
    return out;
  }

  /** What may be selected and summed up with what. */
  private void level(Map<String, Object> level) {
    Set<Object> groupBy = new HashSet<>(list(level.get("$groupBy")));
    for (Object item : list(level.get("$select"))) {
      if (item instanceof String name && !groupBy.contains(name)) {
        throw refused("Plain field \"" + name + "\" in $select must also appear in $groupBy");
      }
    }
    List<Map<String, Object>> functions =
        list(level.get("$select")).stream()
            .filter(Aggregates::isAggregateExpr)
            .map(Values::object)
            .toList();
    for (Map<String, Object> entry : table.strict() ? functions : List.<Map<String, Object>>of()) {
      Object fn = entry.get("$fn");
      boolean either = fn.equals("countDistinct") || Aggregates.ROW_ORDER_FNS.contains(fn);
      for (String field : named(entry)) {
        AtColumn column = table.columns().get(field);
        if (!column.measure() && !(either && column.dimension())) {
          throw refused(
              "Aggregate field \"" + field + "\" is not a " + (either ? "dimension or " : "")
                  + "measure");
        }
      }
    }
    for (Map<String, Object> entry : functions) {
      for (String field : named(entry)) {
        String quantity = table.columns().get(field).quantity();
        if (quantity != null && !groupBy.contains(quantity)) {
          throw refused(
              "Aggregate \"" + entry.get("$fn") + "(" + String.join(", ", named(entry))
                  + ")\" requires \"" + quantity
                  + "\" in $groupBy — quantity-ref-tagged fields must be grouped by their dimension");
        }
      }
    }
  }

  private static void page(Map<String, Object> controls) {
    for (String name : List.of("$limit", "$skip")) {
      Object given = controls.get(name);
      if (given instanceof Number n
          && (!Numbers.isIntegral(n) || n.doubleValue() < 0 || n.doubleValue() > Numbers.MAX_SAFE)) {
        throw RequestException.invalidQuery(
            name, name + " must be an integer from 0, got " + JsValues.number(n.doubleValue()));
      }
    }
  }

  /** Checks the conditions of single functions, and gives them to {@code each}. */
  private static void conditions(Map<String, Object> level, Consumer<Map<String, Object>> each) {
    List<Map<String, Object>> found = new ArrayList<>();
    for (Object item : list(level.get("$select"))) {
      if (!(item instanceof Map) || Values.object(item).get("$where") == null) {
        continue;
      }
      Map<String, Object> entry = Values.object(item);
      String alias = Aggregates.resolveAlias(entry);
      if (Aggregates.ROW_ORDER_FNS.contains(entry.get("$fn"))) {
        throw refused(
            entry.get("$fn") + "() takes no $where (\"" + alias
                + "\") — narrow the rows with the query filter");
      }
      Map<String, Object> where = Values.object(entry.get("$where"));
      String problem = problem(where);
      if (problem != null) {
        throw refused("$where of \"" + alias + "\": " + problem);
      }
      found.add(where);
    }
    found.forEach(each);
  }

  private static void checkConditions(String path, Object having) {
    String problem = problem(having);
    if (problem != null) {
      throw RequestException.invalidQuery(path, problem);
    }
  }

  /** What a condition may not hold here, or null. */
  private static String problem(Object where) {
    String[] found = new String[1];
    FieldGate.eachField(
        where,
        (name, value) -> {
          if (found[0] != null) {
            return;
          }
          if (Filters.hasRelationOp(value)) {
            found[0] =
                "relational predicates ($some / $none) are not supported in a condition — \"" + name
                    + "\"";
          } else if (value instanceof Map<?, ?> ops && ops.containsKey("$geoWithin")) {
            found[0] = "$geoWithin is not supported in a condition — \"" + name + "\"";
          }
        });
    return found[0];
  }

  /** Refuses values the totals cannot have in the condition on groups. */
  private static void values(TotalsLevel level) {
    if (level.having != null) {
      check(level.having, level);
    }
  }

  private static void check(Map<String, Object> where, TotalsLevel level) {
    FieldGate.eachField(
        where,
        (name, value) -> level.result(name).column().kinds().check(name, value));
  }

  /** Refuses arithmetic with anything but numbers, and too much of it. */
  private void expressions(Map<String, Object> level, Map<String, Object> resolved) {
    List<String> issues = new ArrayList<>();
    Set<Object> groupBy = new HashSet<>(list(level.get("$groupBy")));
    // (whether each computed column holds numbers)
    Map<String, Boolean> numbers = new HashMap<>();
    for (Object item : list(level.get("$select"))) {
      if (Aggregates.isAggregateExpr(item)) {
        Map<String, Object> entry = Values.object(item);
        numbers.put(
            Aggregates.resolveAlias(entry),
            ((String) entry.get("$fn")).startsWith("count")
                || table.columns().get((String) entry.get("$field")).operand());
      } else if (Aggregates.isAggregateOfExpr(item) || Aggregates.isSelectArithExpr(item)) {
        numbers.put(Aggregates.resolveAlias(Values.object(item)), true);
      }
    }
    List<Map<String, Object>> exprs = list(resolved.get("exprs")).stream().map(Values::object).toList();
    for (Map<String, Object> entry : exprs) {
      boolean rows = entry.get("level").equals("row");
      for (Object raw : list(entry.get("names"))) {
        String name = (String) raw;
        if (!rows && numbers.containsKey(name)) {
          if (!numbers.get(name)) {
            issues.add("\"" + name + "\" is not numeric and cannot be used in an expression");
          }
          continue;
        }
        AtColumn column = table.columns().get(name);
        if (column == null) {
          continue;
        }
        if (!column.operand()) {
          issues.add(
              "Field \"" + name + "\" is not numeric — arithmetic needs a number field (not"
                  + " decimal, long, timestamp or text)");
        }
        if (rows && table.strict() && !column.measure()) {
          issues.add("Expression operand \"" + name + "\" is not a measure");
        }
        if (rows && column.quantity() != null && !groupBy.contains(column.quantity())) {
          issues.add(
              "Expression \"" + entry.get("alias") + "\" requires \"" + column.quantity()
                  + "\" in $groupBy — quantity-ref-tagged fields must be grouped by their"
                  + " dimension");
        }
      }
    }
    for (Object item : list(level.get("$select"))) {
      if (Aggregates.isAggregateExpr(item)) {
        checkSeriesTime(Values.object(item));
      }
    }
    // (a mere number of groups adds nothing up)
    if (!Boolean.TRUE.equals(level.get("$count")) || level.get("$having") != null) {
      for (Object item : list(level.get("$select"))) {
        if (Aggregates.isAggregateExpr(item)) {
          Map<String, Object> entry = Values.object(item);
          Object fn = entry.get("$fn");
          if ((fn.equals("sum") || fn.equals("avg"))
              && entry.get("$field") instanceof String field
              && table.columns().containsKey(field)
              && !ADDED_UP.contains(table.columns().get(field).design())) {
            issues.add(
                "Field \"" + field + "\" is not numeric — " + fn
                    + " needs a number, decimal or long field");
          }
        }
      }
    }
    for (Object item : list(level.get("$select"))) {
      if (Aggregates.isAggregateExpr(item)
          && Aggregates.ROW_ORDER_FNS.contains(Values.object(item).get("$fn"))
          && Values.object(item).get("$field") instanceof String field
          && table.columns().containsKey(field)
          && !table.columns().get(field).comparable()) {
        issues.add(
            Values.object(item).get("$fn") + "(\"" + field
                + "\") needs a scalar field — not a JSON value or array");
      }
    }
    List<Map<String, Object>> found = new ArrayList<>();
    issues.forEach(issue -> found.add(RequestException.entry("$select", issue, null, null)));
    if (table.strict()) {
      for (Object raw : list(resolved.get("rowOrder"))) {
        String field = (String) Values.object(raw).get("field");
        AtColumn column = table.columns().get(field);
        if (!column.dimension() && !column.measure()) {
          found.add(
              RequestException.entry(
                  "$rowOrder",
                  "$rowOrder field \"" + field + "\" is not a dimension or measure",
                  null,
                  null));
        }
      }
    }
    Map<String, Integer> sizes = new HashMap<>();
    int all = 0;
    boolean large = false;
    for (Map<String, Object> entry : exprs) {
      int size = size(entry.get("expr"), sizes);
      sizes.put((String) entry.get("alias"), size);
      all = Math.min(all + size, Integer.MAX_VALUE / 2);
      if (size > MAX_NODES) {
        large = true;
        found.add(
            RequestException.entry(
                "$select",
                "Expression \"" + entry.get("alias")
                    + "\" is too large once its aliases are expanded (more than " + MAX_NODES
                    + " nodes)",
                null,
                null));
      }
    }
    if (all > MAX_ALL_NODES && !large) {
      found.add(
          RequestException.entry(
              "$select",
              "The expressions of this query are too large together (more than " + MAX_ALL_NODES
                  + " nodes once their aliases are expanded)",
              null,
              null));
    }
    if (!found.isEmpty()) {
      throw RequestException.invalidQuery(found);
    }
  }

  private static int size(Object expr, Map<String, Integer> sizes) {
    if (!(expr instanceof Map)) {
      return expr instanceof String name ? sizes.getOrDefault(name, 1) : 1;
    }
    long sum = 1;
    for (Object arg : list(Values.object(expr).get("$args"))) {
      sum += size(arg, sizes);
    }
    return (int) Math.min(sum, Integer.MAX_VALUE / 2);
  }

  private static RequestException refused(String message) {
    return RequestException.invalidQuery("$select", message);
  }

  private static List<?> list(Object value) {
    return value instanceof List<?> list ? list : List.of();
  }
}
