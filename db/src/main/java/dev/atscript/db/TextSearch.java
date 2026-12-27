package dev.atscript.db;

import dev.atscript.db.SearchTerm.Range;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The text search of a table: by its full-text indexes, or without one through the fields marked
 * {@code @db.column.searchable}.
 */
final class TextSearch {
  private record Field(String path, Range prefix) {}

  /**
   * The excerpt of a field, made by the database from the rows it returns.
   *
   * @param as the column it comes in
   * @param query the term as an SQL database reads it, or null
   */
  record Excerpt(SearchIndex index, AtColumn column, AtColumn as, Sql query, int size) {}

  /**
   * What a request searches for.
   *
   * @param filter the client's own, with the search in it when no index serves it
   * @param index the one asked, or null
   * @param match what the index finds, or null
   * @param ignored whether there is a term, but no field to look for it in
   * @param blank whether an index is asked for no words at all, which finds nothing
   */
  record Search(
      Map<String, Object> filter, SearchIndex index, SearchIndex.Match match, boolean ignored,
      boolean blank) {}

  private static final Pattern SPECIAL = Pattern.compile("[.*+?^${}()|\\[\\]\\\\/]");

  private final AtTable table;
  private final List<SearchIndex> indexes = new ArrayList<>();
  private final List<Field> fields = new ArrayList<>();
  private final AtColumn excerpt;

  TextSearch(AtTable table, List<?> indexes, List<?> fields) {
    this.table = table;
    for (Object raw : indexes) {
      this.indexes.add(table.dialect().searchIndex(Values.object(raw), table));
    }
    for (Object raw : fields) {
      Map<String, Object> field = Values.object(raw);
      this.fields.add(
          new Field((String) field.get("path"), SearchIndex.bounds(field.get("prefix"))));
    }
    this.excerpt =
        indexes.isEmpty()
            ? null
            : new AtColumn(
                Map.of(
                    "path", "$snippet", "column", "$snippet", "design", "string", "sql", "TEXT",
                    "node", table.columns().values().iterator().next().type()),
                table.dialect(),
                false,
                false);
  }

  // ── What clients are told ─────────────────────────────────────────────────

  /** Whether a search that names no index finds something for these rules. */
  boolean available(ReadRules rules) {
    return indexes.isEmpty()
        ? fields.stream().anyMatch(field -> table.visible(field.path, rules))
        : byDefault().visible(table, rules);
  }

  /** The fields that a search looks through which names no index. */
  List<String> searched() {
    return indexes.isEmpty() ? fields.stream().map(Field::path).toList() : byDefault().paths;
  }

  /** The indexes that read nothing the rules hide. */
  List<SearchIndex> indexes(ReadRules rules) {
    return indexes.stream().filter(index -> index.visible(table, rules)).toList();
  }

  /** Whether any search finds something for these rules. */
  boolean usable(ReadRules rules) {
    return available(rules) || !indexes(rules).isEmpty();
  }

  /** The controls of a search no request can use. */
  Set<String> without(ReadRules rules) {
    Set<String> out = new HashSet<>();
    boolean none = indexes(rules).isEmpty();
    if (indexes(rules).stream().noneMatch(SearchIndex::excerpts)) {
      out.add("snippet");
    }
    if (none && !indexes.isEmpty()) {
      out.add("index");
    }
    if (!(indexes.isEmpty() && fields.isEmpty()) && none && !available(rules)) {
      out.addAll(Set.of("search", "fuzzy", "rank"));
    }
    return out;
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  private SearchIndex byDefault() {
    return indexes.stream().filter(index -> index.byDefault).findFirst().orElse(indexes.get(0));
  }

  private SearchIndex named(String name) {
    return indexes.stream()
        .filter(index -> index.name.equals(name))
        .findFirst()
        .or(() -> indexes.stream().filter(index -> name.equals(index.key)).findFirst())
        .orElse(null);
  }

  /** The term to look for, or null: also when it is one to find the meaning of. */
  private static String term(Map<String, Object> controls) {
    return controls.containsKey("$vector") ? null : text(controls, "$search");
  }

  private static String text(Map<String, Object> controls, String name) {
    return controls.get(name) instanceof String text && !text.isEmpty() ? text : null;
  }

  /**
   * Refuses an index or an excerpt that is not there for the request. An index over a hidden field
   * is as good as none: what it finds would tell the field.
   */
  void check(Map<String, Object> controls, ReadRules rules) {
    if (controls.get("$snippet") instanceof String raw) {
      String field = Snippet.parse(raw).field();
      table.gate().select(field, rules);
      table.gate().excerpt(field);
    }
    if (term(controls) == null || indexes.isEmpty()) {
      return;
    }
    String name = text(controls, "$index");
    SearchIndex index = name == null ? byDefault() : named(name);
    if (index == null || !index.visible(table, rules)) {
      throw name == null
          ? RequestException.invalidQuery("$search", "No search index available")
          : RequestException.invalidQuery("$index", "Search index \"" + name + "\" not found");
    }
  }

  /** The search of checked controls. */
  Search of(
      Database database, Map<String, Object> filter, Map<String, Object> controls,
      ReadRules rules) {
    String term = term(controls);
    if (term == null) {
      return new Search(filter, null, null, false, false);
    }
    if (indexes.isEmpty()) {
      Map<String, Object> found = through(term, rules);
      return new Search(
          found == null ? filter : filter.isEmpty() ? found : Map.of("$and", List.of(filter, found)),
          null,
          null,
          found == null,
          false);
    }
    String name = text(controls, "$index");
    SearchIndex index = name == null ? byDefault() : named(name);
    return new Search(
        filter,
        index,
        index.match(
            database,
            term,
            !Boolean.FALSE.equals(controls.get("$rank")),
            (String) controls.get("$fuzzy")),
        false,
        SearchTerm.blank(term));
  }

  /**
   * The condition that a marked field has the term somewhere in its text, or in the digits of its
   * number; null when the rules show none of them.
   */
  private Map<String, Object> through(String term, ReadRules rules) {
    List<Object> any = new ArrayList<>();
    boolean none = true;
    for (Field field : fields) {
      if (!table.visible(field.path, rules)) {
        continue;
      }
      none = false;
      if (field.prefix == null) {
        String literal = SPECIAL.matcher(term).replaceAll(Matcher.quoteReplacement("\\") + "$0");
        any.add(Map.of(field.path, Map.of("$regex", "/" + literal + "/i")));
        continue;
      }
      for (Range range : SearchTerm.startingWith(term, field.prefix)) {
        Map<String, Object> between = new LinkedHashMap<>();
        between.put("$gte", range.from());
        between.put("$lte", range.to());
        any.add(Map.of(field.path, between));
      }
    }
    return none ? null : Map.of("$or", any);
  }

  /** Refuses an excerpt of anything but rows an index finds. */
  void checkExcerpt(Map<String, Object> controls) {
    if (!(controls.get("$snippet") instanceof String raw)) {
      return;
    }
    if (Boolean.TRUE.equals(controls.get("$count"))) {
      throw RequestException.invalidQuery(
          "$snippet", "$snippet applies to rows — it cannot be combined with $count");
    }
    if (table.gate().holdsSecret(Snippet.parse(raw).field())) {
      throw RequestException.unknownField(Snippet.parse(raw).field());
    }
    if (term(controls) != null && indexes.isEmpty()) {
      throw RequestException.unsupported(
          "$snippet",
          "$snippet needs the database's text search — this $search is not served by a search index");
    }
  }

  /** The excerpt the controls ask for, or null. */
  Excerpt excerpt(Search search, Map<String, Object> controls) {
    if (!(controls.get("$snippet") instanceof String raw)) {
      return null;
    }
    if (search.index == null) {
      throw RequestException.invalidQuery(
          "$snippet",
          "$snippet applies to the rows of a text search ($search) — not to this read");
    }
    if (!search.index.excerpts()) {
      throw RequestException.unsupported(
          "$snippet",
          "Search index \"" + search.index.name + "\" of table \"" + table.name()
              + "\" cannot return snippets ($snippet)");
    }
    Snippet asked = Snippet.parse(raw);
    AtColumn column = table.columns().get(asked.field());
    if (column == null || !search.index.hasText(column) || !column.design().equals("string")) {
      throw RequestException.invalidQuery(
          "$snippet",
          "Field \"" + asked.field() + "\" is not a text field of search index \""
              + search.index.name + "\"");
    }
    Sql query = search.match instanceof SearchIndex.SqlMatch match ? match.query() : null;
    return new Excerpt(search.index, column, excerpt, query, asked.size());
  }
}
