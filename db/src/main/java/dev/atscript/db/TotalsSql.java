package dev.atscript.db;

import dev.atscript.db.FilterSql.Operand;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.db.TotalsLevel.Computed;
import dev.atscript.db.TotalsLevel.Order;
import dev.atscript.db.TotalsLevel.Source;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** The statements of a {@link TotalsLevel}, for PostgreSQL. */
final class TotalsSql {
  /** Times a calendar is reckoned with; others are in no bucket. */
  private static final String FROM_TIME = "86400000";
  private static final String TO_TIME = "32503680000000";

  private static final Pattern ZONE = Pattern.compile("[A-Za-z0-9_+\\-/]+");

  /** The types whose values have a least one, so that MIN can tell any of equal ones. */
  private static final Pattern ORDERED =
      Pattern.compile(
          "(?:smallint|int2|integer|int|int4|bigint|int8|real|float4|double precision|float8"
              + "|numeric|decimal|money|text|varchar|character varying|char|character|bpchar|date"
              + "|time|timetz|timestamp|timestamptz|interval)\\b.*");

  private final TotalsLevel level;
  private final Sql from;
  private final Sql where;
  private final Function<Map<String, Object>, Sql> conditions;

  /** What each computed column is made of, by alias, in the order they are selected. */
  private final Map<String, String> made = new LinkedHashMap<>();

  /** The columns telling whether a row meets the condition of a function, by its alias. */
  private final Map<String, String> flags = new LinkedHashMap<>();

  /**
   * @param from what the rows come from
   * @param conditions writes a condition on them
   */
  TotalsSql(
      TotalsLevel level, Sql from, Sql where, Function<Map<String, Object>, Sql> conditions) {
    this.level = level;
    this.from = from;
    this.where = where;
    this.conditions = conditions;
    for (List<Computed> some : List.of(level.functions, level.overExpressions)) {
      for (Computed one : some) {
        if (one.where() != null) {
          flags.put(one.alias(), Sql.quote("__as_w" + flags.size()));
        }
      }
    }
    for (Computed one : level.functions) {
      made.put(one.alias(), filtered(one, call(one)));
    }
    for (Computed one : level.overExpressions) {
      String of = expression(one.expr(), name -> Sql.quote(level.source(name).column().name()));
      made.put(one.alias(), filtered(one, one.fn().toUpperCase(java.util.Locale.ROOT) + "(" + of + ")"));
    }
    for (int i = 0; i < level.picks.size(); i++) {
      made.put(level.picks.get(i).alias(), any(pick(i), level.computed.get(level.picks.get(i).alias())));
    }
    for (Computed one : level.expressions) {
      made.put(
          one.alias(),
          expression(
              one.expr(),
              name ->
                  made.containsKey(name)
                      ? made.get(name)
                      : Sql.quote(level.result(name).column().name())));
    }
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** One row for each group. */
  Sql rows() {
    List<String> columns = new ArrayList<>();
    level.plain.forEach(column -> columns.add(Sql.quote(column.name())));
    columns.addAll(bucketColumns());
    made.forEach((alias, text) -> columns.add(text + " AS " + Sql.quote(alias)));
    Sql source = source(true);
    Sql having = having();
    StringBuilder text =
        new StringBuilder("SELECT ").append(String.join(", ", columns)).append(source.text());
    text.append(groups()).append(having.text());
    List<Object> params = new ArrayList<>(source.params());
    params.addAll(having.params());
    if (!level.sort.isEmpty()) {
      text.append(" ORDER BY ").append(order(level.sort, false));
    }
    if (level.limit != null) {
      text.append(" LIMIT ?");
      params.add(level.limit);
    }
    if (level.skip != null) {
      text.append(level.limit == null ? " LIMIT ALL" : "").append(" OFFSET ?");
      params.add(level.skip);
    }
    return new Sql(text.toString(), params);
  }

  /** The number of groups; null when there is one, whatever the rows. */
  Sql count() {
    Sql having = having();
    boolean conditional = !having.text().isEmpty();
    if (level.groupBy.isEmpty() && !conditional) {
      // (nothing computed either: every row counts)
      return level.computed.isEmpty()
          ? Sql.join(List.of(from, where), " WHERE ", "SELECT COUNT(*) AS \"count\" FROM ", "")
          : null;
    }
    Sql source = source(conditional && readsRows());
    List<String> buckets = bucketColumns();
    String inner =
        level.groupBy.isEmpty()
            ? "COUNT(*)"
            : buckets.isEmpty() ? "1" : String.join(", ", buckets);
    List<Object> params = new ArrayList<>(source.params());
    params.addAll(having.params());
    return new Sql(
        "SELECT COUNT(*) AS \"count\" FROM (SELECT " + inner + source.text() + groups()
            + having.text() + ") AS \"_groups\"",
        params);
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /**
   * The rows the groups are made of. With conditions on single functions, and for the first or last
   * row of a group, each row first gets columns telling that.
   */
  private Sql source(boolean marked) {
    if (!marked || flags.isEmpty() && level.picks.isEmpty()) {
      return Sql.join(List.of(from, where), " WHERE ", " FROM ", "");
    }
    List<Sql> columns = new ArrayList<>();
    for (String name : read()) {
      columns.add(new Sql(Sql.quote(name), List.of()));
    }
    for (List<Computed> some : List.of(level.functions, level.overExpressions)) {
      for (Computed one : some) {
        if (one.where() != null) {
          columns.add(
              Sql.join(
                  List.of(conditions.apply(one.where())), "", "(", ") AS " + flags.get(one.alias())));
        }
      }
    }
    String partition =
        level.groupBy.isEmpty()
            ? ""
            : "PARTITION BY " + level.groupBy.stream().map(this::group).collect(joined()) + " ";
    for (int i = 0; i < level.picks.size(); i++) {
      Computed one = level.picks.get(i);
      columns.add(
          new Sql(
              "FIRST_VALUE(" + Sql.quote(one.of().get(0).name()) + ") OVER (" + partition
                  + "ORDER BY " + order(level.rowOrder, one.fn().equals("last")) + ") AS " + pick(i),
              List.of()));
    }
    Sql rows = Sql.join(List.of(from, where), " WHERE ", " FROM ", ") AS \"__as_rows\"");
    return Sql.join(List.of(Sql.join(columns, ", ", " FROM (SELECT ", ""), rows), "", "", "");
  }

  /** The columns of the rows the groups and functions read. */
  private Set<String> read() {
    Set<String> out = new LinkedHashSet<>();
    for (String key : level.groupBy) {
      if (!level.buckets.containsKey(key)) {
        out.add(level.source(key).column().name());
      }
    }
    level.buckets.values().forEach(bucket -> out.add(bucket.of().name()));
    level.plain.forEach(column -> out.add(column.name()));
    for (List<Computed> some : List.of(level.functions, level.overExpressions)) {
      some.forEach(one -> one.of().forEach(column -> out.add(column.name())));
    }
    return out;
  }

  private static String pick(int i) {
    return Sql.quote("__as_fl" + i);
  }

  // ── Groups ────────────────────────────────────────────────────────────────

  private String groups() {
    return level.groupBy.isEmpty()
        ? ""
        : " GROUP BY " + level.groupBy.stream().map(this::group).collect(joined());
  }

  private static java.util.stream.Collector<CharSequence, ?, String> joined() {
    return Collectors.joining(", ");
  }

  private String group(String key) {
    Bucket bucket = level.buckets.get(key);
    return bucket == null ? Sql.quote(level.source(key).column().name()) : bucket(bucket);
  }

  private List<String> bucketColumns() {
    return level.buckets.values().stream()
        .map(bucket -> bucket(bucket) + " AS " + Sql.quote(bucket.alias()))
        .toList();
  }

  /** The condition on groups, or an empty text. A name there is what it stands for, not its alias. */
  private Sql having() {
    if (level.having == null) {
      return Sql.NOTHING;
    }
    Sql out =
        FilterSql.having(
            level.having,
            name ->
                new Operand(
                    level.result(name).column(),
                    made.containsKey(name) ? made.get(name) : group(name)));
    return out.text().equals(Sql.ALWAYS.text())
        ? Sql.NOTHING
        : new Sql(" HAVING " + out.text(), out.params());
  }

  /** Whether the condition on groups needs the columns only marked rows have. */
  private boolean readsRows() {
    Set<String> names = new HashSet<>();
    FieldGate.eachField(level.having, (name, value) -> reads(name, names));
    return level.picks.stream().anyMatch(one -> names.contains(one.alias()))
        || flags.keySet().stream().anyMatch(names::contains);
  }

  private void reads(String name, Set<String> into) {
    if (into.add(name)) {
      for (Computed one : level.expressions) {
        if (one.alias().equals(name)) {
          dev.atscript.query.Arith.arithNames(one.expr()).forEach(inner -> reads(inner, into));
        }
      }
    }
  }

  /** Without a word on them, rows without a value come first, and last in a descending order. */
  private static String order(List<Order> keys, boolean reverse) {
    List<String> out = new ArrayList<>();
    for (Order key : keys) {
      boolean descending = key.descending() != reverse;
      boolean first = key.nulls() == null ? !descending : key.nulls().equals("first") != reverse;
      // (PostgreSQL puts them after every value by itself)
      out.add(
          Sql.quote(key.column()) + (descending ? " DESC" : " ASC")
              + (first == descending ? "" : first ? " NULLS FIRST" : " NULLS LAST"));
    }
    return String.join(", ", out);
  }

  // ── Functions ─────────────────────────────────────────────────────────────

  private String filtered(Computed one, String call) {
    String flag = flags.get(one.alias());
    return flag == null ? call : call + " FILTER (WHERE " + flag + ")";
  }

  private String call(Computed one) {
    List<String> of = one.of().stream().map(column -> Sql.quote(column.name())).toList();
    return switch (one.fn()) {
      case "count" -> "COUNT(" + (of.isEmpty() ? "*" : of.get(0)) + ")";
      case "countDistinct" ->
          of.size() == 1
              ? "COUNT(DISTINCT " + of.get(0) + ")"
              // (a list with a missing value is no combination, and is not counted)
              : "COUNT(DISTINCT CASE WHEN "
                  + of.stream().map(name -> name + " IS NOT NULL").collect(Collectors.joining(" AND "))
                  + " THEN (" + String.join(", ", of) + ") END)";
      case "sum" -> "SUM(" + of.get(0) + ")";
      case "avg" -> "AVG(" + of.get(0) + ")";
      default -> {
        boolean least = one.fn().equals("min");
        AtColumn held = level.computed.get(one.alias()).held();
        boolean yes = held != null && held.design().equals("boolean");
        yield (yes ? least ? "BOOL_AND" : "BOOL_OR" : least ? "MIN" : "MAX") + "(" + of.get(0) + ")";
      }
    };
  }

  /** Any of the values of a column that is the same in the whole group. */
  private static String any(String column, Source source) {
    String type =
        source.held() == null ? "" : source.held().sqlType().trim().toLowerCase(java.util.Locale.ROOT);
    if (type.startsWith("bool") && !type.endsWith("[]")) {
      return "BOOL_AND(" + column + ")";
    }
    return type.endsWith("[]") || ORDERED.matcher(type).matches()
        ? "MIN(" + column + ")"
        : "(ARRAY_AGG(" + column + "))[1]";
  }

  /** Arithmetic in floating point, whatever the types of the columns; nothing over zero. */
  private static String expression(Object expr, Function<String, String> names) {
    if (expr instanceof Number n) {
      return number(JsValues.number(n.doubleValue()));
    }
    if (expr instanceof String name) {
      return number(names.apply(name));
    }
    Map<String, Object> node = Values.object(expr);
    String op = (String) node.get("$op");
    List<String> args = new ArrayList<>();
    ((List<?>) node.get("$args")).forEach(arg -> args.add(expression(arg, names)));
    if (op.equals("coalesce")) {
      return "COALESCE(" + String.join(", ", args) + ")";
    }
    if (args.size() == 1) {
      return "(-" + args.get(0) + ")";
    }
    return op.equals("/")
        ? "(" + args.get(0) + " / NULLIF(" + args.get(1) + ", 0))"
        : "(" + args.get(0) + " " + op + " " + args.get(1) + ")";
  }

  private static String number(String text) {
    return "CAST(" + text + " AS DOUBLE PRECISION)";
  }

  // ── Calendar ──────────────────────────────────────────────────────────────

  /**
   * The first day of the bucket in its time zone ({@code 2024-02-26}), or the hour. The zone is
   * written into the text: with a parameter the groups would not be those of the column.
   */
  private static String bucket(Bucket bucket) {
    if (!ZONE.matcher(bucket.zone()).matches()) {
      throw RequestException.invalidQuery("$select", "Unknown time zone \"" + bucket.zone() + "\"");
    }
    String column = Sql.quote(bucket.of().name());
    String time =
        "(to_timestamp(" + column + "::double precision / 1000) AT TIME ZONE '" + bucket.zone() + "')";
    String day = time + "::date";
    String start =
        switch (bucket.unit()) {
          case "hour" -> time;
          case "day" -> day;
          case "week" ->
              "(" + day + " - ((EXTRACT(ISODOW FROM " + day + ")::int - " + bucket.weekStart()
                  + " + 7) % 7))";
          case "month", "quarter", "year" ->
              "date_trunc('" + bucket.unit() + "', " + day + "::timestamp)";
          default -> throw new IllegalArgumentException("Unknown unit: " + bucket.unit());
        };
    String format = bucket.unit().equals("hour") ? "YYYY-MM-DD\"T\"HH24\":00\"" : "YYYY-MM-DD";
    return "CASE WHEN " + column + " >= " + FROM_TIME + " AND " + column + " < " + TO_TIME
        + " THEN to_char(" + start + "::timestamp, '" + format + "') END";
  }
}
