package dev.atscript.db;

import dev.atscript.db.MongoFilter.Where;
import dev.atscript.db.MongoSearchIndex.MongoMatch;
import dev.atscript.db.SearchTerm.Range;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.Document;

/** An index of Atlas Search: {@code @db.mongo.search.*}. */
final class AtlasSearchIndex extends SearchIndex {
  /** Where to look for a term; {@code in} are the lists of objects around it, the outermost first. */
  private record Clause(String op, Object path, List<String> in) {}

  private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]");

  private final String index;

  /** Whether it has all fields, so that {@link #texts} names none. */
  private final boolean every;

  /** How many letters of a word may differ where the request does not say, or null. */
  private final Integer edits;

  private final List<Clause> clauses = new ArrayList<>();

  AtlasSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
    Map<String, Object> atlas = Values.object(raw.get("atlas"));
    index = (String) atlas.get("index");
    every = atlas.containsKey("every");
    edits = atlas.get("fuzzy") instanceof java.lang.Number n ? (Integer) n.intValue() : null;
    for (Object entry : (List<?>) atlas.get("any")) {
      Map<?, ?> clause = (Map<?, ?>) entry;
      List<String> paths = strings(clause.get("paths"));
      clauses.add(
          new Clause(
              (String) clause.get("op"),
              paths.equals(List.of("*"))
                  ? new Document("wildcard", "*")
                  : paths.size() == 1 ? paths.get(0) : paths,
              clause.get("in") == null ? List.of() : strings(clause.get("in"))));
    }
    if (clauses.isEmpty()) {
      clauses.add(new Clause("text", new Document("wildcard", "*"), List.of()));
    }
    if (every) {
      paths.addAll(table.columns().keySet());
      paths.addAll(table.inside());
    }
  }

  private static List<String> strings(Object raw) {
    return ((List<?>) raw).stream().map(String.class::cast).toList();
  }

  // ── What a term finds ─────────────────────────────────────────────────────

  @Override
  Match match(Database database, String term, boolean ranked, String fuzzy) {
    String query = SearchTerm.withoutBars(term);
    Integer distance = edits(term, fuzzy);
    List<Document> any = new ArrayList<>();
    for (Clause clause : clauses) {
      Document asked = new Document("query", query).append("path", clause.path);
      if (distance != null) {
        asked.append("fuzzy", new Document("maxEdits", distance));
      }
      Document found = new Document(clause.op, asked);
      for (int i = clause.in.size() - 1; i >= 0; i--) {
        found =
            new Document(
                "embeddedDocument",
                new Document("path", clause.in.get(i)).append("operator", found));
      }
      any.add(found);
    }
    for (Number number : numbersOf(term)) {
      Document asked = new Document("path", number.column().name());
      Range range = number.range();
      Object from = MongoValues.plain(range.from());
      any.add(
          range.from() == range.to()
              ? new Document("equals", asked.append("value", from))
              : new Document(
                  "range",
                  asked.append("gte", from).append("lte", MongoValues.plain(range.to()))));
    }
    Document search = new Document("index", index);
    if (any.size() == 1) {
      search.putAll(any.get(0));
    } else {
      search.append("compound", new Document("should", any).append("minimumShouldMatch", 1));
    }
    // (the best rows come first by themselves)
    return new MongoMatch(
        new Where(new Document("$search", search), List.of()),
        ranked ? List.of() : List.of(MongoSearchIndex.BY_ID));
  }

  /** What is like a number is another number: only a request can ask for that. */
  private Integer edits(String term, String fuzzy) {
    if (fuzzy != null) {
      double asked = Numbers.ofJs(fuzzy);
      return asked == 1 || asked == 2 ? (Integer) (int) asked : null;
    }
    return hasNumbers() && SearchTerm.integer(term) != null ? null : edits;
  }

  // ── Excerpts ──────────────────────────────────────────────────────────────

  @Override
  boolean excerpts() {
    return true;
  }

  /** (Atlas marks nothing in lists of objects) */
  @Override
  boolean hasText(AtColumn column) {
    return (every || super.hasText(column)) && !column.within();
  }

  /** The stage of a match, for rows that are told where in a field the term was found. */
  static Document marking(Document stage, AtColumn column) {
    Document search = new Document((Document) stage.get("$search"));
    return new Document(
        "$search",
        search.append(
            "highlight", new Document("path", column.name()).append("maxNumPassages", 1)));
  }

  /**
   * The excerpt clients get.
   *
   * @param passages the parts of the field with a hit, as Atlas tells them
   * @param whole the value of the field
   */
  static List<Map<String, Object>> excerpt(Object passages, Object whole, int size) {
    if (!(passages instanceof List<?> all) || !(whole instanceof String text)) {
      return List.of();
    }
    Document best = null;
    for (Object one : all) {
      if (one instanceof Document passage
          && passage.get("texts") instanceof List<?>
          && (best == null || score(passage) > score(best))) {
        best = passage;
      }
    }
    if (best == null) {
      return List.of();
    }
    StringBuilder plain = new StringBuilder();
    StringBuilder marked = new StringBuilder();
    for (Object one : (List<?>) best.get("texts")) {
      Document part = (Document) one;
      String value = part.get("value") instanceof String s ? s : "";
      plain.append(value);
      marked.append("hit".equals(part.get("type")) ? Snippet.hit(value) : value);
    }
    int at = text.indexOf(plain.toString());
    return Snippet.of(
        marked.toString(),
        size,
        at < 0 || WORD.matcher(text.substring(0, at)).find(),
        at < 0 || WORD.matcher(text.substring(at + plain.length())).find());
  }

  private static double score(Document passage) {
    return passage.get("score") instanceof java.lang.Number n ? n.doubleValue() : 0;
  }
}
