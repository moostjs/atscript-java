package dev.atscript.db;

import dev.atscript.db.SearchTerm.Range;
import dev.atscript.db.TextSearch.Excerpt;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** A full-text index, with the whole numbers it finds rows by beside their text. */
abstract class SearchIndex {
  /** A field found by its number: the very number, or its first digits within {@code prefix}. */
  private record Member(AtColumn column, Range prefix) {}

  /** What a term finds, for the {@link RowSource} of the table. */
  interface Match {}

  /**
   * What a term finds with SQL.
   *
   * @param best the rows with the best ones first
   * @param query the term as the database reads it, or null for an index without text
   */
  record SqlMatch(Sql condition, SqlRows.Rows best, Sql query) implements Match {}

  /** A number the term is, or the first digits of: that of a column within a range. */
  record Number(AtColumn column, Range range) {}

  final String name;

  /** The name older clients may call it by, or null. */
  final String key;

  final String description;
  final boolean byDefault;

  /** {@code all} or {@code any} of the words; null when nothing is said. */
  final String mode;

  final List<AtColumn> texts = new ArrayList<>();

  /** All it finds rows by: also fields in lists of objects, which are no columns. */
  final List<String> paths = new ArrayList<>();

  /** What a hit in each of {@link #texts} counts. */
  final List<Double> weights = new ArrayList<>();

  /** The primary key, for rows that are equally good; may be empty. */
  final String keyOrder;

  private final List<Member> numbers = new ArrayList<>();

  SearchIndex(Map<String, Object> raw, AtTable table) {
    name = (String) raw.get("name");
    key = (String) raw.get("key");
    description = (String) raw.get("description");
    mode = (String) raw.get("match");
    byDefault = raw.containsKey("default");
    for (Object entry : (List<?>) raw.get("text")) {
      Map<?, ?> member = (Map<?, ?>) entry;
      String path = (String) member.get("path");
      paths.add(path);
      AtColumn column = table.columns().get(path);
      if (column != null) {
        texts.add(column);
        weights.add(member.get("weight") instanceof java.lang.Number w ? w.doubleValue() : 1.0);
      }
    }
    for (Object entry : (List<?>) raw.get("integers")) {
      Map<?, ?> member = (Map<?, ?>) entry;
      String path = (String) member.get("path");
      paths.add(path);
      numbers.add(new Member(table.columns().get(path), bounds(member.get("prefix"))));
    }
    keyOrder =
        table.primaryKey().stream()
            .map(path -> Sql.quote(table.columns().get(path).name()) + " ASC")
            .collect(Collectors.joining(", "));
  }

  /** The numbers {@code [from, to]} of the layout holds, or null for none given. */
  static Range bounds(Object raw) {
    if (!(raw instanceof List<?> ends)) {
      return null;
    }
    double from = Math.ceil(((java.lang.Number) ends.get(0)).doubleValue());
    double to = Math.floor(((java.lang.Number) ends.get(1)).doubleValue());
    return new Range((long) Math.max(from, 0), (long) Math.min(to, Numbers.MAX_SAFE));
  }

  /** Whether the request may read every field the index finds rows by. */
  final boolean visible(AtTable table, ReadRules rules) {
    return paths.stream()
        .allMatch(path -> !table.gate().writeOnly(path) && table.visible(path, rules));
  }

  /** Whether there can be an excerpt of a field. */
  boolean hasText(AtColumn column) {
    return texts.contains(column);
  }

  final boolean hasNumbers() {
    return !numbers.isEmpty();
  }

  /**
   * What the term finds.
   *
   * @param ranked whether how well it is met tells which rows are best
   * @param fuzzy how many letters may differ, as the request says; null where it says nothing
   */
  abstract Match match(Database database, String term, boolean ranked, String fuzzy);

  /** Whether the database marks what is found in a text; the next three are for that. */
  boolean excerpts() {
    return false;
  }

  /** What a page of rows has to give besides {@code columns} for {@link #excerpts}. */
  String withSource(List<AtColumn> columns, AtColumn column) {
    throw new UnsupportedOperationException();
  }

  /** {@code columns} of a page, with the marked text of a field in each row. */
  Sql excerpts(List<AtColumn> columns, Sql page, Excerpt excerpt) {
    throw new UnsupportedOperationException();
  }

  /** The excerpt clients get for a marked text. */
  List<Map<String, Object>> told(Object marked, int size) {
    throw new UnsupportedOperationException();
  }

  /** The numbers the term finds rows by. */
  final List<Number> numbersOf(String term) {
    Long exact = SearchTerm.integer(term);
    if (exact == null) {
      return List.of();
    }
    List<Number> out = new ArrayList<>();
    for (Member member : numbers) {
      List<Range> ranges =
          member.prefix == null
              ? List.of(new Range(exact, exact))
              : SearchTerm.startingWith(term, member.prefix);
      ranges.forEach(range -> out.add(new Number(member.column, range)));
    }
    return out;
  }

  /** The conditions that a number is the one of the term. */
  final List<Sql> numbers(String term) {
    List<Sql> out = new ArrayList<>();
    for (Number number : numbersOf(term)) {
      Range range = number.range();
      String column = Sql.quote(number.column().name());
      String from = number.column().placeholder(range.from());
      out.add(
          range.from() == range.to()
              ? new Sql(column + " = " + from, List.of(range.from()))
              : new Sql(
                  column + " BETWEEN " + from + " AND " + number.column().placeholder(range.to()),
                  List.of(range.from(), range.to())));
    }
    return out;
  }

  /** Any of some conditions. */
  static Sql any(List<Sql> found) {
    return found.isEmpty()
        ? Sql.NEVER
        : found.size() == 1 ? found.get(0) : Sql.join(found, " OR ", "(", ")");
  }

  /** The rows of {@code found}, those with the number of the term first. */
  final SqlRows.Rows ordered(Sql joined, Sql found, List<Sql> same, Sql rank) {
    List<Sql> order = new ArrayList<>();
    if (rank != null) {
      if (!same.isEmpty()) {
        order.add(Sql.join(same, " OR ", "CASE WHEN ", " THEN 0 ELSE 1 END"));
      }
      order.add(rank);
    }
    if (!keyOrder.isEmpty()) {
      order.add(new Sql(keyOrder, List.of()));
    }
    return new SqlRows.Rows(
        joined, found, order.isEmpty() ? Sql.NOTHING : Sql.join(order, ", ", " ORDER BY ", ""));
  }
}
