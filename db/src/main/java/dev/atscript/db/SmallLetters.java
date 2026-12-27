package dev.atscript.db;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import org.bson.Document;

/**
 * The text of a field in small letters, for groups on MongoDB: a collation counts for a whole question,
 * so also for the other fields it groups by, and {@code $toLower} knows the letters a to z only.
 */
final class SmallLetters {
  private static final Pattern ONE = Pattern.compile("^.$", Pattern.DOTALL);

  /** Latin, Greek and Cyrillic, which most texts need: a short list is searched faster. */
  private static final SmallLetters COMMON = new SmallLetters(0x530);

  private static final SmallLetters ALL = new SmallLetters(0x20000);

  /** The capital letters beyond ASCII and, at the same places, their small ones. */
  private final String capitals;

  private final String small;

  private SmallLetters(int end) {
    // (the last sigma of a Greek word is the same letter)
    StringBuilder capitals = new StringBuilder("ς");
    StringBuilder small = new StringBuilder("σ");
    for (int code = 0x80; code < end; code++) {
      if (Character.getType(code) != Character.UPPERCASE_LETTER) {
        continue;
      }
      String letter = Character.toString(code);
      String lower = letter.toLowerCase(Locale.ROOT);
      if (!lower.equals(letter) && ONE.matcher(lower).matches()) {
        capitals.append(letter);
        small.append(lower);
      }
    }
    this.capitals = capitals.toString();
    this.small = small.toString();
  }

  /** What is no text stays as it is, and nothing is null. */
  static Document of(String field) {
    Document capitals =
        new Document(
            "$regexFindAll",
            new Document("input", field).append("regex", "(?=[\\p{Lu}ς])[^\\x00-\\x7F]"));
    Document each =
        new Document("$map", new Document("input", capitals).append("in", "$$this.match"));
    Document text =
        new Document(
            "$reduce",
            new Document("input", new Document("$setUnion", List.of(each)))
                .append("initialValue", new Document("$toLower", field))
                .append("in", COMMON.replaced(ALL.replaced("$$value"))));
    Document ascii =
        MongoExpr.of(
            "$eq", new Document("$strLenBytes", field), new Document("$strLenCP", field));
    return MongoExpr.when(
        MongoExpr.of("$eq", new Document("$type", field), "string"),
        MongoExpr.when(ascii, new Document("$toLower", field), text),
        MongoExpr.orNull(field));
  }

  private Document replaced(Object otherwise) {
    Document found = new Document("at", MongoExpr.of("$indexOfCP", capitals, "$$this"));
    Document replace =
        new Document(
            "$replaceAll",
            new Document("input", "$$value")
                .append("find", "$$this")
                .append(
                    "replacement",
                    new Document("$substrCP", Arrays.asList(small, "$$at", 1))));
    return new Document(
        "$let",
        new Document("vars", found)
            .append("in", MongoExpr.when(MongoExpr.of("$gte", "$$at", 0), replace, otherwise)));
  }
}
