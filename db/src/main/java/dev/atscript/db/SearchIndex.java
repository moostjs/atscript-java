package dev.atscript.db;

import dev.atscript.db.SearchTerm.Range;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;
import java.util.stream.Stream;

/** A full-text index of PostgreSQL, with the whole numbers it finds rows by beside their text. */
final class SearchIndex {
  /** A field found by its number: the very number, or its first digits within {@code prefix}. */
  private record Member(AtColumn column, Range prefix) {}

  /**
   * What a term finds.
   *
   * @param order the best rows first
   * @param query the term as the database reads it, or null for an index without text
   */
  record Match(Sql condition, Sql order, Sql query) {}

  final String name;
  final String key;
  final String description;
  final boolean byDefault;

  /** The text search configuration: the language of the texts. */
  final String config;

  private final String mode;
  private final List<AtColumn> texts;
  private final List<Member> numbers = new ArrayList<>();

  /** The words of a row, exactly as the database has them indexed. */
  private final String vector;

  /** {@code ts_rank(…, } up to the query. */
  private final String rank;

  private final String keyOrder;

  SearchIndex(Map<String, Object> raw, AtTable table) {
    name = (String) raw.get("name");
    key = (String) raw.get("key");
    description = (String) raw.get("description");
    config = (String) raw.get("config");
    mode = (String) raw.get("match");
    byDefault = raw.containsKey("default");
    texts = new ArrayList<>();
    List<Double> weights = new ArrayList<>();
    for (Object entry : (List<?>) raw.get("text")) {
      Map<?, ?> member = (Map<?, ?>) entry;
      texts.add(table.columns().get((String) member.get("path")));
      weights.add(member.get("weight") instanceof Number w ? w.doubleValue() : 1.0);
    }
    for (Object entry : (List<?>) raw.get("integers")) {
      Map<?, ?> member = (Map<?, ?>) entry;
      numbers.add(
          new Member(
              table.columns().get((String) member.get("path")), bounds(member.get("prefix"))));
    }
    vector =
        "to_tsvector('" + config + "', "
            + texts.stream().map(SearchIndex::text).collect(Collectors.joining(" || ' ' || ")) + ")";
    rank = rank(weights);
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
    double from = Math.ceil(((Number) ends.get(0)).doubleValue());
    double to = Math.floor(((Number) ends.get(1)).doubleValue());
    return new Range((long) Math.max(from, 0), (long) Math.min(to, Numbers.MAX_SAFE));
  }

  private static String text(AtColumn column) {
    return "coalesce(" + Sql.quote(column.name()) + ", '')";
  }

  /** The database knows four weights, A to D: the highest get one each, the rest share the last. */
  private String rank(List<Double> weights) {
    List<Double> distinct =
        weights.stream().distinct().sorted(Collections.reverseOrder()).toList();
    if (distinct.size() < 2) {
      return "ts_rank(" + vector + ", ";
    }
    List<String> parts = new ArrayList<>();
    for (int i = 0; i < texts.size(); i++) {
      char letter = (char) ('A' + Math.min(distinct.indexOf(weights.get(i)), 3));
      parts.add(
          "setweight(to_tsvector('" + config + "', " + text(texts.get(i)) + "), '" + letter + "')");
    }
    String shares =
        DoubleStream.of(3, 2, 1, 0)
            .map(i -> distinct.get((int) Math.min(i, distinct.size() - 1)) / distinct.get(0))
            .mapToObj(
                share ->
                    JsValues.number(
                        new BigDecimal(share).setScale(6, RoundingMode.HALF_UP).doubleValue()))
            .collect(Collectors.joining(", "));
    return "ts_rank('{" + shares + "}', " + String.join(" || ", parts) + ", ";
  }

  /** Whether the request may read every field the index finds rows by. */
  boolean visible(AtTable table, ReadRules rules) {
    return Stream.concat(texts.stream(), numbers.stream().map(Member::column))
        .allMatch(column -> !column.writeOnly() && table.visible(column.path(), rules));
  }

  boolean hasText(AtColumn column) {
    return texts.contains(column);
  }

  Match match(String term, boolean ranked) {
    List<Sql> found = new ArrayList<>();
    Sql query = texts.isEmpty() ? null : query(term);
    if (query != null) {
      found.add(new Sql(vector + " @@ " + query.text(), query.params()));
    }
    List<Sql> same = numbers(term);
    found.addAll(same);
    List<Sql> order = new ArrayList<>();
    if (query != null && ranked) {
      if (!same.isEmpty()) {
        order.add(Sql.join(same, " OR ", "CASE WHEN ", " THEN 0 ELSE 1 END"));
      }
      order.add(new Sql(rank + query.text() + ") DESC", query.params()));
    }
    if (!keyOrder.isEmpty()) {
      order.add(new Sql(keyOrder, List.of()));
    }
    return new Match(
        found.isEmpty()
            ? Sql.NEVER
            : found.size() == 1 ? found.get(0) : Sql.join(found, " OR ", "(", ")"),
        order.isEmpty() ? Sql.NOTHING : Sql.join(order, ", ", " ORDER BY ", ""),
        query);
  }

  private List<Sql> numbers(String term) {
    Long exact = SearchTerm.integer(term);
    if (exact == null) {
      return List.of();
    }
    List<Sql> out = new ArrayList<>();
    for (Member member : numbers) {
      String column = Sql.quote(member.column.name());
      for (Range range :
          member.prefix == null
              ? List.of(new Range(exact, exact))
              : SearchTerm.startingWith(term, member.prefix)) {
        String from = member.column.placeholder(range.from());
        out.add(
            range.from() == range.to()
                ? new Sql(column + " = " + from, List.of(range.from()))
                : new Sql(
                    column + " BETWEEN " + from + " AND " + member.column.placeholder(range.to()),
                    List.of(range.from(), range.to())));
      }
    }
    return out;
  }

  /**
   * The term as a {@code tsquery}. Without a mode the database takes every word as it is; with one
   * it knows phrases, {@code or} and {@code -word} itself. It has no bars: each alternative is a
   * query of its own.
   */
  private Sql query(String term) {
    List<List<String>> groups = SearchTerm.groups(term);
    if ("any".equals(mode)) {
      // (among alternatives "not this word" would find nearly every row)
      return call(
          groups.stream()
              .flatMap(List::stream)
              .map(word -> word.replaceFirst("^-+", ""))
              .filter(word -> !word.isEmpty())
              .collect(Collectors.joining(" or ")));
    }
    List<Sql> parts = new ArrayList<>();
    for (List<String> group : groups) {
      if (group.size() > 1) {
        parts.add(Sql.join(group.stream().map(this::call).toList(), " || ", "(", ")"));
      }
    }
    if (parts.isEmpty()) {
      return call(SearchTerm.withoutBars(term));
    }
    String rest =
        groups.stream()
            .filter(group -> group.size() == 1)
            .map(group -> group.get(0))
            .collect(Collectors.joining(" "));
    if (!rest.isEmpty()) {
      parts.add(0, call(rest));
    }
    return parts.size() == 1 ? parts.get(0) : Sql.join(parts, " && ", "(", ")");
  }

  private Sql call(String text) {
    return new Sql(
        (mode == null ? "plainto_tsquery('" : "websearch_to_tsquery('") + config + "', ?)",
        List.of(text));
  }
}
