package dev.atscript.db;

import dev.atscript.Normalizer;
import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import dev.atscript.query.RegExpValue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The WHERE clause of a checked filter. */
final class FilterSql implements FilterVisitor<FilterSql.Part> {
  /**
   * A condition. {@code column} is set for {@code column = value} and {@code column IN (…)}: several
   * of one column joined by or become one IN, which the database can answer from one index scan.
   */
  record Part(Sql sql, AtColumn column, String name) {}

  /** What a name in a condition stands for. */
  record Operand(AtColumn column, String sql) {}

  private static final Pattern REGEX = Pattern.compile("/(.+)/([gimsuy]*)");

  /** As many conditions are joined at once: databases limit how deep a list of them nests. */
  private static final int WIDTH = 100;

  private final Dialect dialect;
  private final AtTable table;
  private final ReadRules rules;

  /** What the columns are of, in a condition on related rows; else null. */
  private final String alias;

  /** Counts the aliases of a statement. */
  private final int[] aliases;

  /** Whose the related rows are. */
  private final Supplier<RowOwner> owner;

  /** What names stand for that are not those of a table; else null. */
  private final Function<String, Operand> operands;

  private final Use use;

  /** What a filter chooses. Only that of rows looks values up: normalized, as they are stored. */
  private enum Use {
    ROWS,
    /** The rows a single function takes. */
    CONDITION,
    /** Groups, by what was computed of them. */
    GROUPS
  }

  private FilterSql(
      AtTable table, ReadRules rules, String alias, int[] aliases, Supplier<RowOwner> owner) {
    this(table.dialect(), table, rules, alias, aliases, owner, null, Use.ROWS);
  }

  private FilterSql(
      Dialect dialect,
      AtTable table,
      ReadRules rules,
      String alias,
      int[] aliases,
      Supplier<RowOwner> owner,
      Function<String, Operand> operands,
      Use use) {
    this.dialect = dialect;
    this.operands = operands;
    this.use = use;
    this.table = table;
    this.rules = rules;
    this.alias = alias;
    this.aliases = aliases;
    this.owner = owner;
  }

  /** The condition on groups. */
  static Sql having(
      Dialect dialect, Map<String, Object> filter, Function<String, Operand> operands) {
    return where(dialect, null, filter, operands, Use.GROUPS);
  }

  /** The condition on the rows a function takes, which are not those of a table. */
  static Sql condition(
      Dialect dialect, Map<String, Object> filter, Function<String, Operand> operands) {
    return where(dialect, null, filter, operands, Use.CONDITION);
  }

  /** The condition on the rows of a table a function takes. */
  static Sql condition(AtTable table, Map<String, Object> filter) {
    return where(table.dialect(), table, filter, null, Use.CONDITION);
  }

  private static Sql where(
      Dialect dialect, AtTable table, Map<String, Object> filter, Function<String, Operand> operands, Use use) {
    FilterSql visitor =
        new FilterSql(
            dialect, table, ReadRules.ALL, null, new int[1], () -> null, operands, use);
    return Filters.walkFilter(filter, visitor).sql();
  }

  private Operand operand(String path) {
    if (operands != null) {
      return operands.apply(path);
    }
    AtColumn column = table.columns().get(path);
    return column == null ? null : new Operand(column, name(column));
  }

  static Sql where(AtTable table, Map<String, Object> filter, Supplier<RowOwner> owner) {
    return where(table, filter, ReadRules.ALL, null, owner);
  }

  /**
   * The rows that meet the filter of a client and {@code scope}. The rules say which related rows
   * the filter of the client sees; {@code scope} is one of them and sees all. Both see the related
   * rows of {@code owner} only.
   */
  static Sql where(
      AtTable table,
      Map<String, Object> filter,
      ReadRules rules,
      Map<String, Object> scope,
      Supplier<RowOwner> owner) {
    int[] aliases = new int[1];
    return part(table, filter, rules, null, aliases, owner)
        .and(part(table, scope, ReadRules.ALL, null, aliases, owner));
  }

  private static Sql part(
      AtTable table,
      Map<String, Object> filter,
      ReadRules rules,
      String alias,
      int[] aliases,
      Supplier<RowOwner> owner) {
    return filter == null || filter.isEmpty()
        ? Sql.ALWAYS
        : Filters.walkFilter(filter, new FilterSql(table, rules, alias, aliases, owner)).sql();
  }

  /** The condition on related rows. */
  private Sql part(AtTable table, Map<String, Object> filter, ReadRules rules, String alias) {
    return part(table, filter, rules, alias, aliases, owner);
  }

  private Sql own(AtTable table, String alias) {
    return part(table, RowOwner.held(table, owner), ReadRules.ALL, alias);
  }

  /** The rows that hold one of {@code keys}, each the values of {@code columns}, as stored. */
  static Sql matching(Dialect dialect, List<AtColumn> columns, List<List<Object>> keys) {
    if (columns.size() == 1) {
      AtColumn column = columns.get(0);
      List<Object> values = new ArrayList<>(keys.size());
      keys.forEach(key -> values.add(param(dialect, column, key.get(0))));
      return dialect.oneOf(column, values);
    }
    List<Sql> rows = new ArrayList<>(keys.size());
    for (List<Object> key : keys) {
      List<Sql> parts = new ArrayList<>(key.size());
      for (int i = 0; i < key.size(); i++) {
        AtColumn column = columns.get(i);
        parts.add(compare(dialect, column, Sql.quote(column.name()), "=", key.get(i)));
      }
      rows.add(Sql.join(parts, " AND ", "", ""));
    }
    return rows.size() == 1 ? rows.get(0) : Sql.join(rows, " OR ", "(", ")");
  }

  private String name(AtColumn column) {
    String name = Sql.quote(column.name());
    return alias == null ? name : alias + "." + name;
  }

  /** Whether there is a related row that meets the filter: {@code EXISTS (SELECT 1 …)}. */
  @Override
  public Part relation(String path, String op, Map<String, Object> operand) {
    AtTable.Relation relation = table.relationNamed(path);
    AtTable target = table.related(relation);
    ReadRules inside = rules.related(path);
    String outer = alias == null ? table.quoted() : alias;
    List<Sql> conditions = new ArrayList<>();
    StringBuilder from = new StringBuilder();
    AtTable.Via via = relation.via();
    String row;
    if (via == null) {
      row = nextAlias();
      from.append(target.quoted()).append(" AS ").append(row);
      conditions.add(equal(row, target, relation.remote(), outer, table, relation.local()));
    } else {
      AtTable between = table.between(relation);
      String link = nextAlias();
      row = nextAlias();
      from.append(between.quoted()).append(" AS ").append(link);
      from.append(" JOIN ").append(target.quoted()).append(" AS ").append(row).append(" ON ");
      from.append(equal(row, target, relation.remote(), link, between, via.remote()).text());
      conditions.add(equal(link, between, via.local(), outer, table, relation.local()));
      conditions.add(own(between, link));
      conditions.add(part(between, via.filter(), ReadRules.ALL, link));
    }
    conditions.add(own(target, row));
    conditions.add(part(target, relation.filter(), ReadRules.ALL, row));
    conditions.add(part(target, operand, inside, row));
    conditions.add(part(target, target.gate().scope(inside), ReadRules.ALL, row));
    conditions.removeIf(condition -> condition == Sql.ALWAYS);
    return plain(
        Sql.join(
            conditions,
            " AND ",
            (op.equals("$none") ? "NOT " : "") + "EXISTS (SELECT 1 FROM " + from + " WHERE ",
            ")"));
  }

  private String nextAlias() {
    return Sql.quote("_rf" + ++aliases[0]);
  }

  private static Sql equal(
      String one, AtTable table, List<String> fields, String other, AtTable of, List<String> to) {
    List<AtColumn> left = table.columns(fields);
    List<AtColumn> right = of.columns(to);
    StringBuilder out = new StringBuilder();
    for (int i = 0; i < left.size(); i++) {
      out.append(i > 0 ? " AND " : "").append(one).append('.').append(Sql.quote(left.get(i).name()));
      out.append(" = ").append(other).append('.').append(Sql.quote(right.get(i).name()));
    }
    return new Sql(out.toString(), List.of());
  }

  @Override
  public Part comparison(String path, String op, Object value) {
    Operand operand = operand(path);
    if (operand == null) {
      return plain(objectTest(path, op, value));
    }
    AtColumn column = operand.column();
    String name = operand.sql();
    return switch (op) {
      case "$eq" -> {
        if (value instanceof RegExpValue) {
          yield plain(regex(column, name, value));
        }
        yield value == null
            ? plain(new Sql(name + " IS NULL", List.of()))
            : new Part(compare(dialect, column, name, "=", lookup(column, value)), column, name);
      }
      case "$ne" -> {
        if (value instanceof RegExpValue) {
          yield not(plain(regex(column, name, value)));
        }
        yield plain(
            value == null
                ? new Sql(name + " IS NOT NULL", List.of())
                : compare(dialect, column, name, "!=", lookup(column, value)));
      }
      case "$gt" -> plain(compare(dialect, column, name, ">", value));
      case "$gte" -> plain(compare(dialect, column, name, ">=", value));
      case "$lt" -> plain(compare(dialect, column, name, "<", value));
      case "$lte" -> plain(compare(dialect, column, name, "<=", value));
      case "$in" -> in(column, name, value, false);
      case "$nin" -> in(column, name, value, true);
      case "$exists" ->
          plain(new Sql(name + ((Boolean) value ? " IS NOT NULL" : " IS NULL"), List.of()));
      case "$regex" -> plain(regex(column, name, value));
      case "$geoWithin" -> plain(GeoSearch.within(dialect, name, value));
      default -> throw new IllegalArgumentException("Unsupported filter operator: " + op);
    };
  }

  private static Part plain(Sql sql) {
    return new Part(sql, null, null);
  }

  /** An equality operand gets the normalizers of the field: values are stored normalized. */
  private Object lookup(AtColumn column, Object value) {
    return use != Use.ROWS || column.type() == null ? value : Normalizer.normalize(column.type(), value);
  }

  private static Object param(Dialect dialect, AtColumn column, Object value) {
    return dialect.param(column, column.kinds().convert(value));
  }

  private static Sql compare(
      Dialect dialect, AtColumn column, String name, String op, Object value) {
    Object param = param(dialect, column, value);
    return new Sql(
        name + " " + op + " " + column.placeholder(param), Collections.singletonList(param));
  }

  private Part in(AtColumn column, String name, Object value, boolean not) {
    List<Object> params = new ArrayList<>();
    for (Object one : (List<?>) value) {
      params.add(param(dialect, column, lookup(column, one)));
    }
    if (params.isEmpty()) {
      return not ? plain(Sql.ALWAYS) : new Part(Sql.NEVER, column, name);
    }
    boolean mergeable = !not && !params.contains(null);
    return new Part(
        dialect.in(column, name, params, not),
        mergeable ? column : null,
        name);
  }

  private Sql regex(AtColumn column, String name, Object value) {
    String source;
    String flags;
    if (value instanceof RegExpValue regex) {
      source = regex.source();
      flags = regex.flags();
    } else {
      Matcher parts = REGEX.matcher((String) value);
      boolean delimited = parts.matches();
      source = delimited ? parts.group(1) : (String) value;
      flags = delimited ? parts.group(2) : "";
    }
    String text = column.kinds().integerText() ? dialect.digits(name) : name;
    return dialect.matches(column, text, source, flags);
  }

  /** An object kept as columns is null when all of them are. */
  private Sql objectTest(String path, String op, Object value) {
    boolean present = op.equals("$ne") || op.equals("$exists") && (Boolean) value;
    List<Sql> tests = new ArrayList<>();
    for (AtColumn leaf : table.below(path)) {
      tests.add(
          new Sql(name(leaf) + (present ? " IS NOT NULL" : " IS NULL"), List.of()));
    }
    return present ? Sql.join(tests, " OR ", "(", ")") : Sql.join(tests, " AND ", "", "");
  }

  @Override
  public Part and(List<Part> parts) {
    return plain(
        parts.isEmpty()
            ? Sql.ALWAYS
            : join(parts, " AND ", "", ""));
  }

  @Override
  public Part or(List<Part> parts) {
    return plain(
        parts.isEmpty()
            ? Sql.NEVER
            : join(merge(parts), " OR ", "(", ")"));
  }

  private static Sql join(List<Part> parts, String separator, String before, String after) {
    List<Sql> all = parts.stream().map(Part::sql).toList();
    while (all.size() > WIDTH) {
      List<Sql> groups = new ArrayList<>();
      for (int from = 0; from < all.size(); from += WIDTH) {
        int to = Math.min(all.size(), from + WIDTH);
        groups.add(Sql.join(all.subList(from, to), separator, "(", ")"));
      }
      all = groups;
    }
    return Sql.join(all, separator, before, after);
  }

  private List<Part> merge(List<Part> parts) {
    Map<AtColumn, List<Object>> values = new LinkedHashMap<>();
    Map<AtColumn, Integer> counts = new LinkedHashMap<>();
    for (Part part : parts) {
      if (part.column != null) {
        values.computeIfAbsent(part.column, k -> new ArrayList<>()).addAll(part.sql.params());
        counts.merge(part.column, 1, Integer::sum);
      }
    }
    if (use == Use.GROUPS || counts.values().stream().noneMatch(count -> count > 1)) {
      return parts;
    }
    List<Part> out = new ArrayList<>();
    for (Part part : parts) {
      if (part.column == null || counts.get(part.column) == 1) {
        out.add(part);
        continue;
      }
      List<Object> all = values.remove(part.column);
      if (all != null) {
        out.add(
            all.isEmpty()
                ? part
                : new Part(dialect.in(part.column, part.name, all, false), part.column, part.name));
      }
    }
    return out;
  }

  @Override
  public Part not(Part part) {
    return plain(new Sql("NOT (" + part.sql.text() + ")", part.sql.params()));
  }
}
