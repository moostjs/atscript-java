package dev.atscript.db;

import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.DoubleStream;

/** A full-text index of PostgreSQL. */
final class PostgresSearchIndex extends SearchIndex {
  /** The text search configuration: the language of the texts. */
  private final String config;

  /** The words of a row, exactly as the database has them indexed. */
  private final String vector;

  /** {@code ts_rank(…, } up to the query. */
  private final String rank;

  PostgresSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
    config = (String) raw.get("config");
    vector =
        "to_tsvector('" + config + "', "
            + texts.stream()
                .map(PostgresSearchIndex::text)
                .collect(Collectors.joining(" || ' ' || "))
            + ")";
    rank = rank(weights);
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

  @Override
  Match match(Database database, String term, boolean ranked, String fuzzy) {
    List<Sql> found = new ArrayList<>();
    Sql query = texts.isEmpty() ? null : query(term);
    if (query != null) {
      found.add(new Sql(vector + " @@ " + query.text(), query.params()));
    }
    List<Sql> same = numbers(term);
    found.addAll(same);
    Sql condition = any(found);
    Sql best =
        query == null || !ranked
            ? null
            : new Sql(rank + query.text() + ") DESC", query.params());
    return new SqlMatch(condition, ordered(Sql.NOTHING, condition, same, best), query);
  }

  @Override
  boolean excerpts() {
    return true;
  }

  @Override
  String withSource(List<AtColumn> columns, AtColumn column) {
    return RowSql.names(RowSource.with(columns, List.of(column)));
  }

  /** (around the page, so that only its rows are gone through; they keep their order) */
  @Override
  Sql excerpts(List<AtColumn> columns, Sql page, Excerpt excerpt) {
    StringBuilder text = new StringBuilder("SELECT ");
    columns.forEach(column -> text.append("p.").append(Sql.quote(column.name())).append(", "));
    text.append("ts_headline('").append(config).append("', p.");
    text.append(Sql.quote(excerpt.column().name())).append(", ").append(excerpt.query().text());
    text.append(", ?) AS \"$snippet\" FROM (").append(page.text()).append(") AS p");
    List<Object> params = new ArrayList<>(excerpt.query().params());
    params.add(Snippet.OPTIONS);
    params.addAll(page.params());
    return new Sql(text.toString(), params);
  }

  @Override
  List<Map<String, Object>> told(Object marked, int size) {
    return Snippet.of(marked, size);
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
