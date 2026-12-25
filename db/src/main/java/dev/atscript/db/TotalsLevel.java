package dev.atscript.db;

import dev.atscript.query.Aggregates;
import dev.atscript.query.Arith;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * A checked query for totals: groups of rows and what is computed of each. It reads the rows of a
 * table, or those another level gives.
 */
final class TotalsLevel {
  /**
   * A column this level reads or gives.
   *
   * @param held the field whose values the column holds, or null for others: a count, a sum of
   *     plain numbers
   * @param kind {@code number}, {@code decimal}, {@code long}, {@code boolean}, or null for others
   * @param field whether it is a field of the table, not something computed
   */
  record Source(AtColumn column, AtColumn held, String kind, boolean field) {
    static Source of(AtColumn column) {
      return new Source(column, column, kindOf(column), true);
    }
  }

  /** One of the computed entries of {@code $select}: over the fields {@code of}, or {@code expr}. */
  record Computed(
      String alias, String fn, List<AtColumn> of, Object expr, Map<String, Object> where) {}

  /** The start of the day, week, … of a time, as text. */
  record Bucket(String alias, AtColumn of, String unit, String zone, int weekStart) {}

  /** A key of an order. {@code nulls} is {@code first}, {@code last} or null. */
  record Order(String name, String column, boolean descending, String nulls) {}

  /** The names of groups: fields, and aliases of buckets. */
  final List<String> groupBy = new ArrayList<>();

  /** The fields of {@code $select}. */
  final List<AtColumn> plain = new ArrayList<>();

  final Map<String, Bucket> buckets = new LinkedHashMap<>();
  final List<Computed> functions = new ArrayList<>();
  final List<Computed> overExpressions = new ArrayList<>();

  /** {@code first} and {@code last}: a value of one row of the group. */
  final List<Computed> picks = new ArrayList<>();

  /** Expressions over the other computed columns, each after those it reads. */
  final List<Computed> expressions = new ArrayList<>();

  /** What tells which row of a group is the first. */
  final List<Order> rowOrder = new ArrayList<>();

  final List<Order> sort = new ArrayList<>();
  final Map<String, Object> having;
  final Long limit;
  final Long skip;

  private final Function<String, Source> sources;
  private final UnaryOperator<String> names;

  /** The computed columns by alias. */
  final Map<String, Source> computed = new LinkedHashMap<>();

  /**
   * @param names what a computed column is called in the database
   * @param sources what the level reads, by name
   * @param resolved the answer of {@link Aggregates#resolveBuckets} for it
   * @param nulls where groups without a value go in {@code $sort}, by what the query says
   * @param rowNulls the same of rows in {@code $rowOrder}
   * @param ties the columns that tell rows apart which are equal in {@code $rowOrder}
   */
  TotalsLevel(
      UnaryOperator<String> names,
      Map<String, Object> controls,
      Function<String, Source> sources,
      Map<String, Object> resolved,
      Nulls nulls,
      Nulls rowNulls,
      List<String> ties) {
    this.names = names;
    this.sources = sources;
    for (Object raw : list(resolved.get("buckets"))) {
      Map<String, Object> bucket = Values.object(raw);
      String alias = (String) bucket.get("alias");
      buckets.put(
          alias,
          new Bucket(
              alias,
              sources.apply((String) bucket.get("field")).column(),
              (String) bucket.get("unit"),
              (String) bucket.get("tz"),
              ((Number) bucket.get("weekStartIso")).intValue()));
      computed.put(alias, column(alias, null, null, "text"));
    }
    Map<String, Map<String, Object>> conditions = new LinkedHashMap<>();
    for (Object item : list(controls.get("$select"))) {
      if (item instanceof String name) {
        plain.add(sources.apply(name).column());
        continue;
      }
      Map<String, Object> entry = Values.object(item);
      String alias = Aggregates.resolveAlias(entry);
      Map<String, Object> where = Values.object(entry.get("$where"));
      if (Aggregates.isAggregateExpr(entry)) {
        function(alias, (String) entry.get("$fn"), entry.get("$field"), where);
      } else if (Aggregates.isAggregateOfExpr(entry)) {
        conditions.put(alias, where);
      }
    }
    for (Object raw : list(resolved.get("exprs"))) {
      Map<String, Object> entry = Values.object(raw);
      String alias = (String) entry.get("alias");
      Object expr = entry.get("expr");
      if (entry.get("level").equals("row")) {
        List<AtColumn> of = columns(Arith.arithNames(expr));
        overExpressions.add(
            new Computed(alias, (String) entry.get("fn"), of, expr, conditions.get(alias)));
      } else {
        expressions.add(new Computed(alias, null, List.of(), expr, null));
      }
      computed.put(alias, column(alias, null, "number", "number"));
    }
    for (Object key : list(controls.get("$groupBy"))) {
      groupBy.add((String) key);
    }
    for (Object raw : list(resolved.get("rowOrder"))) {
      Map<String, Object> key = Values.object(raw);
      String field = (String) key.get("field");
      rowOrder.add(
          new Order(
              field,
              sources.apply(field).column().name(),
              (Boolean) key.get("desc"),
              rowNulls.of(field, (String) key.get("nulls"))));
    }
    for (String tie : rowOrder.isEmpty() ? List.<String>of() : ties) {
      if (rowOrder.stream().noneMatch(key -> key.column.equals(tie))) {
        rowOrder.add(new Order(tie, tie, false, null));
      }
    }
    Map<?, ?> asked = controls.get("$nulls") instanceof Map<?, ?> map ? map : Map.of();
    if (controls.get("$sort") instanceof Map<?, ?> keys) {
      keys.forEach(
          (key, direction) -> {
            String name = (String) key;
            String placed = (String) asked.get(name);
            sort.add(
                new Order(
                    name,
                    result(name).column().name(),
                    ((Number) direction).intValue() < 0,
                    result(name).field ? nulls.of(name, placed) : placed));
          });
    }
    having = Values.object(controls.get("$having"));
    limit = controls.get("$limit") instanceof Number n ? (Long) n.longValue() : null;
    skip = controls.get("$skip") instanceof Number n ? (Long) n.longValue() : null;
  }

  /** Where rows without a value go, by what the query asks and the field says. */
  interface Nulls {
    String of(String name, String asked);
  }

  private void function(String alias, String fn, Object field, Map<String, Object> where) {
    List<String> names =
        field instanceof List<?> several
            ? several.stream().map(String.class::cast).toList()
            : field.equals("*") ? List.of() : List.of((String) field);
    Computed made = new Computed(alias, fn, columns(names), null, where);
    boolean pick = Aggregates.ROW_ORDER_FNS.contains(fn);
    (pick ? picks : functions).add(made);
    if (fn.startsWith("count")) {
      computed.put(alias, column(alias, null, "number", "count"));
      return;
    }
    Source of = sources.apply(names.get(0));
    boolean exact = "decimal".equals(of.kind) || "long".equals(of.kind);
    if (fn.equals("sum") || fn.equals("avg")) {
      String kind = !exact ? "number" : fn.equals("sum") ? of.kind : "decimal";
      computed.put(
          alias,
          new Source(
              AtColumn.computed(
                  alias,
                  this.names.apply(alias),
                  kind,
                  ValueKinds.computed(kind.equals("long") ? "longs" : kind),
                  "",
                  true),
              exact ? of.held : null,
              kind,
              false));
      return;
    }
    AtColumn column =
        AtColumn.holding(
            of.held,
            alias,
            this.names.apply(alias),
            design(of.kind),
            of.held == null ? ValueKinds.computed(of.kind) : of.held.kinds(),
            of.column.sqlType(),
            of.column.summed());
    computed.put(alias, new Source(column, of.held, of.kind, false));
  }

  private Source column(String alias, AtColumn held, String kind, String values) {
    return new Source(
        AtColumn.computed(
            alias, this.names.apply(alias), design(kind), ValueKinds.computed(values), "", false),
        held,
        kind,
        false);
  }

  private static String design(String kind) {
    return kind == null ? "string" : kind;
  }

  private static String kindOf(AtColumn column) {
    if (column.encrypted()) {
      return null;
    }
    return switch (column.design()) {
      case "number", "decimal", "long", "boolean" -> column.design();
      default -> null;
    };
  }

  private List<AtColumn> columns(List<String> names) {
    return names.stream().map(name -> sources.apply(name).column()).toList();
  }

  private static List<?> list(Object value) {
    return value instanceof List<?> list ? list : List.of();
  }

  boolean arithmetic() {
    return !overExpressions.isEmpty() || !expressions.isEmpty();
  }

  /** What the level reads by that name; null for a name it does not know. */
  Source source(String name) {
    return sources.apply(name);
  }

  /** A column of the groups: something computed, or a field they share. */
  Source result(String name) {
    Source own = computed.get(name);
    return own == null ? sources.apply(name) : own;
  }

  /** The columns in the order the statement gives them. */
  List<AtColumn> columns() {
    List<AtColumn> out = new ArrayList<>(plain);
    buckets.keySet().forEach(alias -> out.add(computed.get(alias).column));
    for (List<Computed> some : List.of(functions, overExpressions, picks, expressions)) {
      some.forEach(one -> out.add(computed.get(one.alias).column));
    }
    return out;
  }
}
