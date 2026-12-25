package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.atscript.db.MssqlSearchIndex.Words;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What a search term is for the full-text search of SQL Server. */
class MssqlSearchIndexTest {
  private static final Set<String> COMMON = Set.of("the", "of", "x", "y");

  private static List<String> all(String term) {
    Words words = MssqlSearchIndex.words(term, true, false, COMMON);
    return words == null ? null : words.every();
  }

  private static String any(String term, boolean forms) {
    Words words = MssqlSearchIndex.words(term, false, forms, Set.of());
    assertEquals(List.of(words.rank()), words.every());
    return words.rank();
  }

  @Test
  void quotesEveryWord() {
    assertEquals("\"quick\" OR \"fox\"", any("quick  fox", false));
    assertEquals("\"AND\" OR \"NOT\" OR \"a~b\" OR \"&!c\"", any("AND NOT a~b &!c", false));
    assertEquals("\"green leaf\" OR \"red\"", any("\"green leaf\" red", false));
    assertEquals("\"ab\" OR \"open\"", any("a\"b \"open", false));
  }

  @Test
  void knowsPrefixes() {
    assertEquals("\"lea*\" OR \"gree*\"", any("lea* gree**", true));
  }

  /** (a phrase and the start of a word stay as they are) */
  @Test
  void asksForOtherFormsOfAWord() {
    assertEquals(
        "FORMSOF(INFLECTIONAL, \"run\") OR \"run fast\" OR \"ru*\"",
        any("run \"run fast\" ru*", true));
  }

  @Test
  void requiresEveryGroup() {
    assertEquals(List.of("\"leaf\" OR \"leaves\"", "\"green\""), all("leaf|leaves green"));
    assertEquals(
        "\"leaf\" OR \"leaves\" OR \"green\"",
        MssqlSearchIndex.words("leaf|leaves green", true, false, COMMON).rank());
  }

  /** A word that is in no index would find nothing. */
  @Test
  void leavesOutCommonWords() {
    assertEquals(List.of("\"fox\""), all("The x-y \"of the\" fox"));
    assertEquals(List.of("\"the\" OR \"fox\"", "\"the*\""), all("the|fox the*"));
    assertNull(all("the of"));
  }

  @Test
  void findsNothingWithoutAWord() {
    for (String term : List.of("(", "|", "- ' *", "\"", "\"\"")) {
      assertNull(all(term), term);
      assertNull(MssqlSearchIndex.words(term, false, true, Set.of()), term);
    }
  }

  @Test
  void refusesWhatIsTooLong() {
    RequestException refused =
        assertThrows(RequestException.class, () -> any("word ".repeat(401), false));
    assertEquals(400, refused.status());
    assertEquals(4000, any("w".repeat(3998), false).length());
  }
}
