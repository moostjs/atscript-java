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

/** The statements of a {@link TotalsLevel}. */
final class TotalsSql {
  private static final Pattern ZONE = Pattern.compile("[A-Za-z0-9_+\\-/]+");

  private final Dialect dialect;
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
      Dialect dialect,
      TotalsLevel level,
      Sql from,
      Sql where,
      Function<Map<String, Object>, Sql> conditions) {
    this.dialect = dialect;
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
      made.put(
          one.alias(),
          filtered(one, one.fn().toUpperCase(java.util.Locale.ROOT) + "(" + gated(one, of) + ")"));
    }
    for (int i = 0; i < level.picks.size(); i++) {
      made.put(level.picks.get(i).alias(), dialect.any(pick(i), level.computed.get(level.picks.get(i).alias()).held()));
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
    return rows(false);
  }

  /** The same for a query around it. */
  Sql inner() {
    return rows(!dialect.ordersInside() && level.limit == null && level.skip == null);
  }

  private Sql rows(boolean unordered) {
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
    boolean ordered = !level.sort.isEmpty() && !unordered;
    if (ordered) {
      text.append(" ORDER BY ").append(order(level.sort, false, this::value));
    }
    dialect.page(text, params, ordered, level.limit, level.skip);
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
            ? dialect.unnamed("COUNT(*)")
            : buckets.isEmpty() ? dialect.unnamed("1") : String.join(", ", buckets);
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
              dialect.flag(conditions.apply(one.where())).then(" AS " + flags.get(one.alias())));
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
                  + "ORDER BY " + order(level.rowOrder, one.fn().equals("last"), null) + dialect.frame()
                  + ") AS " + pick(i),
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
            dialect,
            level.having,
            name -> new Operand(level.result(name).column(), value(name)));
    return out.text().equals(Sql.ALWAYS.text())
        ? Sql.NOTHING
        : new Sql(" HAVING " + out.text(), out.params());
  }

  /** What a column of the answer is, for use within an expression. */
  private String value(String name) {
    return made.containsKey(name)
        ? made.get(name)
        : level.buckets.containsKey(name) && dialect.namesBuckets() ? Sql.quote(name) : group(name);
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
  private String order(List<Order> keys, boolean reverse, Function<String, String> values) {
    List<String> out = new ArrayList<>();
    for (Order key : keys) {
      boolean descending = key.descending() != reverse;
      boolean first = key.nulls() == null ? !descending : key.nulls().equals("first") != reverse;
      out.add(
          values == null
              ? dialect.order(Sql.quote(key.column()), descending, first)
              : dialect.order(
                  Sql.quote(key.column()), values.apply(key.name()), descending, first));
    }
    return String.join(", ", out);
  }

  // ── Functions ─────────────────────────────────────────────────────────────

  private String filtered(Computed one, String call) {
    String flag = flags.get(one.alias());
    return flag == null || !dialect.filters() ? call : call + " FILTER (WHERE " + flag + ")";
  }

  /** What a function is of, where it can have no condition: nothing for the rows left out. */
  private String gated(Computed one, String of) {
    String flag = flags.get(one.alias());
    return flag == null || dialect.filters()
        ? of
        : "CASE WHEN " + dialect.isSet(flag) + " THEN " + of + " END";
  }

  private String every(Computed one) {
    String gated = gated(one, "1");
    return gated.equals("1") ? "*" : gated;
  }

  private String call(Computed one) {
    List<String> of =
        one.of().stream().map(column -> gated(one, Sql.quote(column.name()))).toList();
    return switch (one.fn()) {
      case "count" -> "COUNT(" + (of.isEmpty() ? every(one) : of.get(0)) + ")";
      case "countDistinct" ->
          of.size() == 1
              ? "COUNT(DISTINCT " + of.get(0) + ")"
              : dialect.countDistinct(of);
      case "sum" -> dialect.total("SUM", one.of().get(0), of.get(0));
      case "avg" -> dialect.total("AVG", one.of().get(0), of.get(0));
      default -> {
        boolean least = one.fn().equals("min");
        AtColumn held = level.computed.get(one.alias()).held();
        boolean yes = held != null && held.design().equals("boolean");
        yield dialect.extreme(least, yes, of.get(0));
      }
    };
  }

  /** Arithmetic in floating point, whatever the types of the columns; nothing over zero. */
  private String expression(Object expr, Function<String, String> names) {
    if (expr instanceof Number n) {
      return dialect.floating(JsValues.number(n.doubleValue()));
    }
    if (expr instanceof String name) {
      return dialect.floating(names.apply(name));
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

  // ── Calendar ──────────────────────────────────────────────────────────────

  private String bucket(Bucket bucket) {
    if (!ZONE.matcher(bucket.zone()).matches()) {
      throw RequestException.invalidQuery("$select", "Unknown time zone \"" + bucket.zone() + "\"");
    }
    return dialect.bucket(Sql.quote(bucket.of().name()), bucket);
  }
}
