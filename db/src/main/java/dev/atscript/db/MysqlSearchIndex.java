package dev.atscript.db;

import dev.atscript.db.SqlRows.Rows;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;

/** A {@code FULLTEXT} index of MySQL. */
final class MysqlSearchIndex extends SearchIndex {
  /** The characters words are made of there: any other one ends a word. */
  private static final String LETTER = letters();

  private static final Pattern WORD = Pattern.compile(LETTER + "+");
  private static final Pattern PREFIX = Pattern.compile(LETTER + "\\*+$");

  /** Words it leaves out of an index unless told otherwise, as those of one or two letters. */
  private static final Set<String> COMMON =
      Set.of(
          "a", "about", "an", "are", "as", "at", "be", "by", "com", "de", "en", "for", "from",
          "how", "i", "in", "is", "it", "la", "of", "on", "or", "that", "the", "this", "to", "was",
          "what", "when", "where", "who", "will", "with", "und", "www");
  private static final int MIN_WORD = 3;

  private final String table;
  private final String keys;
  private final boolean several;

  /** {@code MATCH (…) AGAINST (?)}: how well a row meets the term. */
  private final String met;

  MysqlSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
    this.table = table.quoted();
    keys = RowSql.names(table.columns(table.primaryKey()));
    several = table.primaryKey().size() > 1;
    met =
        "MATCH(" + RowSql.names(texts) + ") AGAINST(? IN "
            + (all() ? "BOOLEAN" : "NATURAL LANGUAGE") + " MODE)";
  }

  private static String letters() {
    try (InputStream in = MysqlSearchIndex.class.getResourceAsStream("innodb-letters.txt")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\n", "");
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private boolean all() {
    return "all".equals(mode);
  }

  @Override
  Match match(Database database, String term, boolean ranked, String fuzzy) {
    List<Sql> same = numbers(term);
    Sql query =
        texts.isEmpty()
            ? null
            : new Sql(met, List.of(all() ? everyWord(term) : SearchTerm.withoutBars(term)));
    List<Sql> found = new ArrayList<>(query == null ? List.of() : List.of(query));
    found.addAll(same);
    Sql condition = same.isEmpty() || keys.isEmpty() ? any(found) : byKey(found);
    Rows best =
        ordered(
            Sql.NOTHING, condition, same, query == null || !ranked ? null : query.then(" DESC"));
    return new SqlMatch(condition, best, query);
  }

  /** (each condition has an index of its own, but none serves them all at once) */
  private Sql byKey(List<Sql> found) {
    List<Sql> parts =
        found.stream()
            .map(
                one ->
                    new Sql(
                        "SELECT " + keys + " FROM " + table + " WHERE " + one.text(), one.params()))
            .toList();
    return Sql.join(
        parts,
        " UNION ",
        (several ? "(" + keys + ")" : keys) + " IN (SELECT " + keys + " FROM (",
        ") AS \"_atscript_search\")");
  }

  // ── Terms ─────────────────────────────────────────────────────────────────

  /**
   * The term with every word required. What a client writes is divided into words as the database
   * does it, so that nothing of it is an operator. A word that is in no index stays optional: to
   * require it would find nothing.
   */
  private static String everyWord(String term) {
    List<String> out = new ArrayList<>();
    for (List<String> group : SearchTerm.groups(term)) {
      List<List<String>> choices =
          group.stream().map(MysqlSearchIndex::parts).filter(parts -> !parts.isEmpty()).toList();
      if (choices.size() < 2) {
        choices.forEach(out::addAll);
        continue;
      }
      boolean required =
          choices.stream().anyMatch(parts -> parts.stream().anyMatch(part -> part.startsWith("+")));
      List<String> inner =
          choices.stream()
              .map(
                  parts ->
                      parts.size() == 1
                          ? parts.get(0).replaceFirst("^\\+", "")
                          : "(" + String.join(" ", parts) + ")")
              .toList();
      out.add((required ? "+(" : "(") + String.join(" ", inner) + ")");
    }
    return String.join(" ", out);
  }

  private static List<String> parts(String token) {
    String phrase = SearchTerm.phrase(token);
    List<String> words =
        WORD.matcher(phrase == null ? token : phrase).results().map(MatchResult::group).toList();
    if (phrase != null) {
      return words.isEmpty()
          ? List.of()
          : List.of(
              (words.stream().anyMatch(MysqlSearchIndex::indexed) ? "+\"" : "\"")
                  + String.join(" ", words) + "\"");
    }
    boolean prefix = PREFIX.matcher(token).find();
    List<String> out = new ArrayList<>();
    for (int i = 0; i < words.size(); i++) {
      String word = words.get(i);
      out.add(
          prefix && i == words.size() - 1
              ? "+" + word + "*"
              : (indexed(word) ? "+" : "") + word);
    }
    return out;
  }

  private static boolean indexed(String word) {
    return word.length() >= MIN_WORD && !COMMON.contains(word.toLowerCase(Locale.ROOT));
  }
}
