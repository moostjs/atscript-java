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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** The WHERE clause of a checked filter, for PostgreSQL. */
final class FilterSql implements FilterVisitor<FilterSql.Part> {
  /**
   * A condition. {@code column} is set for {@code column = value} and {@code column IN (…)}: several
   * of one column joined by or become one IN, which the database can answer from one index scan.
   */
  record Part(Sql sql, AtColumn column) {}

  private static final Pattern REGEX = Pattern.compile("/(.+)/([gimsuy]*)");

  private final AtTable table;

  private FilterSql(AtTable table) {
    this.table = table;
  }

  static Sql where(AtTable table, Map<String, Object> filter) {
    return filter == null || filter.isEmpty()
        ? Sql.ALWAYS
        : Filters.walkFilter(filter, new FilterSql(table)).sql();
  }

  @Override
  public Part comparison(String path, String op, Object value) {
    AtColumn column = table.columns().get(path);
    if (column == null) {
      return plain(objectTest(path, op, value));
    }
    String name = Sql.quote(column.name());
    return switch (op) {
      case "$eq" -> {
        if (value instanceof RegExpValue) {
          yield plain(regex(column, name, value));
        }
        yield value == null
            ? plain(new Sql(name + " IS NULL", List.of()))
            : new Part(compare(column, name, "=", lookup(column, value)), column);
      }
      case "$ne" -> {
        if (value instanceof RegExpValue) {
          yield not(plain(regex(column, name, value)));
        }
        yield plain(
            value == null
                ? new Sql(name + " IS NOT NULL", List.of())
                : compare(column, name, "!=", lookup(column, value)));
      }
      case "$gt" -> plain(compare(column, name, ">", value));
      case "$gte" -> plain(compare(column, name, ">=", value));
      case "$lt" -> plain(compare(column, name, "<", value));
      case "$lte" -> plain(compare(column, name, "<=", value));
      case "$in" -> in(column, name, value, false);
      case "$nin" -> in(column, name, value, true);
      case "$exists" ->
          plain(new Sql(name + ((Boolean) value ? " IS NOT NULL" : " IS NULL"), List.of()));
      case "$regex" -> plain(regex(column, name, value));
      default -> throw new IllegalArgumentException("Unsupported filter operator: " + op);
    };
  }

  private static Part plain(Sql sql) {
    return new Part(sql, null);
  }

  /** An equality operand gets the normalizers of the field: values are stored normalized. */
  private static Object lookup(AtColumn column, Object value) {
    return Normalizer.normalize(column.type(), value);
  }

  private static Sql compare(AtColumn column, String name, String op, Object value) {
    Object param = column.kinds().convert(value);
    return new Sql(
        name + " " + op + " " + column.placeholder(param), Collections.singletonList(param));
  }

  private static Part in(AtColumn column, String name, Object value, boolean not) {
    List<Object> params = new ArrayList<>();
    for (Object one : (List<?>) value) {
      params.add(column.kinds().convert(lookup(column, one)));
    }
    if (params.isEmpty()) {
      return plain(not ? Sql.ALWAYS : Sql.NEVER);
    }
    boolean mergeable = !not && !params.contains(null);
    return new Part(
        inList(column, name, params, not ? " NOT IN (" : " IN ("), mergeable ? column : null);
  }

  private static Sql inList(AtColumn column, String name, List<Object> params, String open) {
    StringBuilder text = new StringBuilder(name).append(open);
    for (int i = 0; i < params.size(); i++) {
      text.append(i > 0 ? ", " : "").append(column.placeholder(params.get(i)));
    }
    return new Sql(text.append(")").toString(), params);
  }

  private static Sql regex(AtColumn column, String name, Object value) {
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
    String text =
        column.kinds().integerText() ? "CAST(CAST(" + name + " AS BIGINT) AS TEXT)" : name;
    return new Sql(text + (flags.contains("i") ? " ~* ?" : " ~ ?"), List.of(source));
  }

  /** An object kept as columns is null when all of them are. */
  private Sql objectTest(String path, String op, Object value) {
    boolean present = op.equals("$ne") || op.equals("$exists") && (Boolean) value;
    List<Sql> tests = new ArrayList<>();
    for (AtColumn leaf : table.below(path)) {
      tests.add(
          new Sql(Sql.quote(leaf.name()) + (present ? " IS NOT NULL" : " IS NULL"), List.of()));
    }
    return present ? Sql.join(tests, " OR ", "(", ")") : Sql.join(tests, " AND ", "", "");
  }

  @Override
  public Part and(List<Part> parts) {
    return plain(
        parts.isEmpty()
            ? Sql.ALWAYS
            : Sql.join(parts.stream().map(Part::sql).toList(), " AND ", "", ""));
  }

  @Override
  public Part or(List<Part> parts) {
    return plain(
        parts.isEmpty()
            ? Sql.NEVER
            : Sql.join(merge(parts).stream().map(Part::sql).toList(), " OR ", "(", ")"));
  }

  private static List<Part> merge(List<Part> parts) {
    Map<AtColumn, List<Object>> values = new LinkedHashMap<>();
    Map<AtColumn, Integer> counts = new LinkedHashMap<>();
    for (Part part : parts) {
      if (part.column != null) {
        values.computeIfAbsent(part.column, k -> new ArrayList<>()).addAll(part.sql.params());
        counts.merge(part.column, 1, Integer::sum);
      }
    }
    if (counts.values().stream().noneMatch(count -> count > 1)) {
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
        String name = Sql.quote(part.column.name());
        out.add(new Part(inList(part.column, name, all, " IN ("), part.column));
      }
    }
    return out;
  }

  @Override
  public Part not(Part part) {
    return plain(new Sql("NOT (" + part.sql.text() + ")", part.sql.params()));
  }
}
