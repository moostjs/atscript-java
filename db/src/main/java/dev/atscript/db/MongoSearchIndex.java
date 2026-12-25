package dev.atscript.db;

import dev.atscript.db.MongoFilter.Where;
import dev.atscript.db.SearchTerm.Range;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.Document;

/** A text index of a collection, the only one it may have. */
final class MongoSearchIndex extends SearchIndex {
  /** The score of a row, while it is ordered by it. */
  static final String SCORE = "__atscript_score";

  private static final Pattern NO_WORD = Pattern.compile("[^\\p{L}\\p{N}]+");
  static final Document BY_ID = new Document("$sort", new Document("_id", 1));

  /**
   * What a term finds.
   *
   * @param order the stages that put the best rows first
   */
  record MongoMatch(Where condition, List<Document> order) implements Match {}

  MongoSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
  }

  @Override
  Match match(Database database, String term, boolean ranked, String fuzzy) {
    List<Document> any = new ArrayList<>();
    List<Document> same = new ArrayList<>();
    if (!texts.isEmpty()) {
      String text = "all".equals(mode) ? everyWord(term) : SearchTerm.withoutBars(term);
      any.add(new Document("$text", new Document("$search", text)));
    }
    for (Number number : numbersOf(term)) {
      String field = number.column().name();
      Range range = number.range();
      boolean one = range.from() == range.to();
      Object from = MongoValues.plain(range.from());
      Object to = MongoValues.plain(range.to());
      // (the type lets an index serve it that has only the rows with a value)
      Document within = one ? new Document("$eq", from) : new Document("$gte", from).append("$lte", to);
      any.add(new Document(field, within.append("$type", "number")));
      same.add(
          one
              ? new Document("$eq", List.of("$" + field, from))
              : new Document(
                  "$and",
                  List.of(
                      new Document("$gte", List.of("$" + field, from)),
                      new Document("$lte", List.of("$" + field, to)))));
    }
    return new MongoMatch(
        MongoFilter.made(
            any.isEmpty()
                ? new Document("_id", new Document("$in", List.of()))
                : any.size() == 1 ? any.get(0) : new Document("$or", any)),
        texts.isEmpty() || !ranked ? List.of(BY_ID) : best(same));
  }

  /** Those with the number of the term first, then by how well the text is met. */
  private static List<Document> best(List<Document> same) {
    Document score = new Document("text", new Document("$meta", "textScore"));
    Document order = new Document();
    if (!same.isEmpty()) {
      score.append("number", new Document("$or", same));
      order.append(SCORE + ".number", -1);
    }
    order.append(SCORE + ".text", -1).append("_id", 1);
    return List.of(
        new Document("$addFields", new Document(SCORE, score)), new Document("$sort", order));
  }

  /** The term with every word required: each is a phrase, and the database wants all of those. */
  private String everyWord(String term) {
    List<String> out = new ArrayList<>();
    for (List<String> group : SearchTerm.groups(term)) {
      if (group.size() > 1) {
        throw RequestException.unsupported(
            "$search",
            "Search index \"" + name + "\" requires every word (@db.index.fulltext.match \"all\"):"
                + " MongoDB's $text cannot search the alternatives \"" + String.join("|", group)
                + "\"");
      }
      String token = group.get(0);
      String phrase = SearchTerm.phrase(token);
      if (phrase != null) {
        String words = Numbers.trim(phrase.replaceAll("[\"\\\\]", " "));
        out.add(words.isEmpty() ? "" : "\"" + words + "\"");
        continue;
      }
      for (String word : NO_WORD.split(token)) {
        out.add(word.isEmpty() ? "" : "\"" + word + "\"");
      }
    }
    out.removeIf(String::isEmpty);
    return String.join(" ", out);
  }
}
