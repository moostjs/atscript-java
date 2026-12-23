package dev.atscript.db;

import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** A full-text index of SQLite: an FTS5 table beside the one with the rows, joined by rowid. */
final class SqliteSearchIndex extends SearchIndex {
  private static final Pattern BAREWORD = Pattern.compile("[\\p{L}\\p{N}_]+");
  private static final Pattern KEYWORD =
      Pattern.compile("AND|OR|NOT|NEAR", Pattern.CASE_INSENSITIVE);
  private static final Pattern LETTER = Pattern.compile("[\\p{L}\\p{N}]");
  private static final Pattern STARS = Pattern.compile("\\*+$");

  private static final String ROW = Sql.quote("__atscript_rowid");
  private static final String RANK = Sql.quote("__atscript_rank");
  private static final String FOUND = "\"_m\"." + ROW;

  private final String rows;
  private final String table;

  /** Whether words are found by any three letters of them. */
  private final boolean trigram;

  /** The rows with a word, and how well each meets the term: less is better. */
  private final String ranked;

  SqliteSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
    rows = table.quoted();
    this.table = Sql.quote(table.name() + "__fts__" + name);
    trigram =
        raw.get("tokenizer") instanceof String words
            && Arrays.asList(words.split(" ")).contains("trigram");
    String counted =
        weights.stream().allMatch(weight -> weight == 1)
            ? ""
            : weights.stream().map(w -> ", " + JsValues.number(w)).collect(Collectors.joining());
    ranked =
        "SELECT rowid AS " + ROW + ", bm25(" + this.table + counted + ") AS " + RANK + " FROM "
            + this.table + " WHERE " + this.table + " MATCH ?";
  }

  @Override
  Match match(String term, boolean ranked) {
    List<Sql> same = numbers(term);
    if (texts.isEmpty()) {
      Sql condition = any(same);
      return new Match(condition, ordered(Sql.NOTHING, condition, same, null), null);
    }
    Sql query = new Sql("?", List.of(query(term)));
    List<Sql> found = new ArrayList<>();
    found.add(
        new Sql(
            rows + ".rowid IN (SELECT rowid FROM " + table + " WHERE " + table + " MATCH ?)",
            query.params()));
    found.addAll(same);
    Sql condition = any(found);
    return new Match(
        condition,
        ranked ? best(query, same) : ordered(Sql.NOTHING, condition, same, null),
        query);
  }

  /** (the words are looked up once, not for each row that has them) */
  private RowSource.Rows best(Sql query, List<Sql> same) {
    if (same.isEmpty()) {
      return ordered(
          new Sql(
              " JOIN (" + ranked + ") AS \"_m\" ON " + FOUND + " = " + rows + ".rowid",
              query.params()),
          Sql.ALWAYS,
          same,
          new Sql(RANK + " ASC", List.of()));
    }
    List<Sql> found = new ArrayList<>(List.of(new Sql(FOUND + " IS NOT NULL", List.of())));
    found.addAll(same);
    return ordered(
        new Sql(
            " LEFT JOIN (WITH \"_f\" AS MATERIALIZED (" + ranked + ") SELECT * FROM \"_f\") AS"
                + " \"_m\" ON " + FOUND + " = " + rows + ".rowid",
            query.params()),
        any(found),
        same,
        // (a row found by its number only has no rank: after the others)
        new Sql(RANK + " IS NULL, " + RANK + " ASC", List.of()));
  }

  // ── Excerpts ──────────────────────────────────────────────────────────────

  @Override
  String withSource(List<AtColumn> columns, AtColumn column) {
    return RowSql.names(columns) + (columns.isEmpty() ? "" : ", ") + rows + ".rowid AS " + ROW;
  }

  @Override
  Sql excerpts(List<AtColumn> columns, Sql page, Excerpt excerpt) {
    StringBuilder text = new StringBuilder("SELECT ");
    columns.forEach(column -> text.append("p.").append(Sql.quote(column.name())).append(", "));
    text.append("(SELECT snippet(").append(table).append(", ");
    text.append(texts.indexOf(excerpt.column())).append(", ?, ?, ?, ?) FROM ").append(table);
    text.append(" WHERE ").append(table).append(" MATCH ? AND rowid = p.").append(ROW);
    text.append(") AS \"$snippet\" FROM (").append(page.text()).append(") AS p");
    List<Object> params = new ArrayList<>(Snippet.MARKS);
    params.add(excerpt.size());
    params.addAll(excerpt.query().params());
    params.addAll(page.params());
    return new Sql(text.toString(), params);
  }

  /** (the database has cut it already) */
  @Override
  List<Map<String, Object>> told(Object marked, int size) {
    return Snippet.ofClipped(marked);
  }

  // ── Terms ─────────────────────────────────────────────────────────────────

  /**
   * The term in the query language of FTS5. Every word that is more than letters and digits is
   * quoted, so that nothing a client writes is an operator or a mistake.
   */
  private String query(String term) {
    List<List<String>> groups = SearchTerm.groups(term);
    // (beside parentheses a word of no letters would find nothing; elsewhere it is passed over)
    boolean grouped = groups.stream().anyMatch(group -> group.size() > 1);
    List<String> words = new ArrayList<>();
    List<String> choices = new ArrayList<>();
    List<String> all = new ArrayList<>();
    for (List<String> group : groups) {
      List<String> some =
          group.stream()
              .filter(token -> !grouped || known(token))
              .map(SqliteSearchIndex::quoted)
              .filter(token -> token != null)
              .toList();
      if (some.size() > 1) {
        choices.add("(" + String.join(" OR ", some) + ")");
        all.add(choices.get(choices.size() - 1));
      } else {
        words.addAll(some);
        all.addAll(some);
      }
    }
    if (all.isEmpty()) {
      // (a phrase of no words: found nowhere)
      return "\"\"";
    }
    if ("any".equals(mode)) {
      return String.join(" OR ", all);
    }
    if (!words.isEmpty()) {
      choices.add(0, String.join(" ", words));
    }
    return String.join(" AND ", choices);
  }

  /** Whether the index knows anything of a word. */
  private boolean known(String token) {
    String phrase = phrase(token);
    String text = phrase == null ? STARS.matcher(token).replaceFirst("") : phrase;
    return trigram ? text.codePointCount(0, text.length()) >= 3 : LETTER.matcher(text).find();
  }

  private static String phrase(String token) {
    return token.length() > 1 && token.startsWith("\"") && token.endsWith("\"")
        ? token.substring(1, token.length() - 1)
        : null;
  }

  /** The word or phrase, with the star for more letters after it; null for one of nothing. */
  private static String quoted(String token) {
    String phrase = phrase(token);
    if (phrase != null) {
      return SearchTerm.blank(phrase) ? null : Sql.quote(phrase);
    }
    String word = STARS.matcher(token).replaceFirst("");
    if (word.isEmpty()) {
      return null;
    }
    boolean bare = BAREWORD.matcher(word).matches() && !KEYWORD.matcher(word).matches();
    return (bare ? word : Sql.quote(word)) + (word.length() < token.length() ? "*" : "");
  }
}
