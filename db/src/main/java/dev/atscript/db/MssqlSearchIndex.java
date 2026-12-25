package dev.atscript.db;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * A group of fields in the full-text index of a table on SQL Server, which has one at most. It takes
 * in what is written a few seconds later.
 */
final class MssqlSearchIndex extends SearchIndex {
  /** What the server calls the languages of {@code @db.index.fulltext.language}. */
  private static final Map<String, Integer> LANGUAGES =
      Map.ofEntries(
          Map.entry("none", 0), Map.entry("danish", 1030), Map.entry("dutch", 1043),
          Map.entry("english", 1033), Map.entry("finnish", 1035), Map.entry("french", 1036),
          Map.entry("german", 1031), Map.entry("hungarian", 1038), Map.entry("italian", 1040),
          Map.entry("norwegian", 1044), Map.entry("portuguese", 2070), Map.entry("romanian", 1048),
          Map.entry("russian", 1049), Map.entry("spanish", 3082), Map.entry("swedish", 1053),
          Map.entry("turkish", 1055));

  /** The longest condition the server takes. */
  private static final int MOST = 4000;

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
  private static final Pattern STARS = Pattern.compile("\\*+$");
  private static final String RANK = "\"__as_ft\".\"__as_rank\" DESC";

  /**
   * A term as conditions of {@code CONTAINS}.
   *
   * @param every what a row has to meet: one for each word where it needs them all
   * @param rank what tells how well a row meets the term
   */
  record Words(List<String> every, String rank) {}

  private final String table;
  private final String names;
  private final String id;

  /** The language a model names, or null. */
  private final String language;

  private final int lcid;

  /** Whether the index leaves out the words of the server's list, such as "the". */
  private final boolean skipsCommon;

  MssqlSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
    this.table = table.quoted();
    names = "(" + RowSql.names(texts) + ")";
    id = RowSql.names(table.columns(table.primaryKey()));
    language = (String) raw.get("language");
    lcid = LANGUAGES.get(language == null ? "english" : language);
    skipsCommon = !raw.containsKey("every");
  }

  @Override
  Match match(Database database, String term, boolean ranked, String fuzzy) {
    int lcid = MssqlServer.knows(database, this.lcid) ? this.lcid : 0;
    boolean all = "all".equals(mode);
    Words words =
        texts.isEmpty()
            ? null
            : words(
                term,
                all,
                language != null && lcid != 0,
                all && skipsCommon ? MssqlServer.common(database, lcid) : Set.of());
    List<Sql> same = numbers(term);
    List<Sql> found = new ArrayList<>();
    if (words != null) {
      String contains = "CONTAINS(" + names + ", ?, LANGUAGE " + lcid + ")";
      found.add(
          Sql.join(
              words.every.stream().map(one -> new Sql(contains, List.of(one))).toList(),
              " AND ",
              "(",
              ")"));
    }
    found.addAll(same);
    Sql condition = any(found);
    if (words == null || !ranked) {
      return new SqlMatch(condition, ordered(Sql.NOTHING, condition, same, null), null);
    }
    // (such an index needs a primary key of one field)
    Sql best =
        new Sql(
            " LEFT JOIN (SELECT [KEY] AS \"__as_key\", [RANK] AS \"__as_rank\" FROM CONTAINSTABLE("
                + table + ", " + names + ", ?, LANGUAGE " + lcid + ")) AS \"__as_ft\" ON"
                + " \"__as_ft\".\"__as_key\" = " + table + "." + id,
            List.of(words.rank));
    // (a row found by its number only has no rank, which is less than any)
    return new SqlMatch(
        condition, ordered(best, condition, same, new Sql(RANK, List.of())), null);
  }

  /**
   * The term as the server reads it: every word in quotes, so that nothing of it is an operator.
   *
   * @param all whether a row has to have every word
   * @param forms whether other forms of a word are the same word
   * @param common words that are in no index: to require one would find nothing
   * @return null when there is no word in it
   */
  static Words words(String term, boolean all, boolean forms, Set<String> common) {
    List<String> every = new ArrayList<>();
    for (List<String> group : SearchTerm.groups(term)) {
      List<String> choices =
          group.stream().filter(token -> WORD.matcher(token).find()).toList();
      if (choices.isEmpty()
          || all && choices.stream().allMatch(token -> common(token, common))) {
        continue;
      }
      every.add(String.join(" OR ", choices.stream().map(token -> word(token, forms)).toList()));
    }
    if (every.isEmpty()) {
      return null;
    }
    String any = String.join(" OR ", every);
    if (any.length() > MOST) {
      throw RequestException.invalidQuery(
          "$search", "The search text is too long for SQL Server full-text search");
    }
    return new Words(all ? every : List.of(any), any);
  }

  private static boolean common(String token, Set<String> common) {
    return SearchTerm.phrase(token) == null && token.endsWith("*")
        ? false
        : WORD.matcher(token.toLowerCase(Locale.ROOT))
            .results()
            .allMatch(word -> common.contains(word.group()));
  }

  private static String word(String token, boolean forms) {
    String phrase = SearchTerm.phrase(token);
    String text = (phrase == null ? token : phrase).replace("\"", "");
    if (phrase != null) {
      return "\"" + text + "\"";
    }
    if (text.endsWith("*")) {
      return "\"" + STARS.matcher(text).replaceFirst("") + "*\"";
    }
    return forms ? "FORMSOF(INFLECTIONAL, \"" + text + "\")" : "\"" + text + "\"";
  }
}
