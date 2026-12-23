package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The rows of an action a client named by a query: "all that match". */
final class QueryRows {
  private static final Set<String> KEYS =
      Set.of("q", "exclude", "expectCount", "maxRows", "dryRun");

  /**
   * What is asked for.
   *
   * @param most the most rows, unless the client wants fewer
   * @param maxExcluded the most rows the client may leave out
   * @param within the rows of the request
   * @param key the fields to read of each row, by which they are ordered too
   * @param named more fields by which the client may name the rows to leave out, or none
   * @param shown the columns to read beside the key
   */
  record Ask(
      TableActions on,
      String action,
      int most,
      int maxExcluded,
      ReadRules reads,
      Condition within,
      List<String> key,
      List<String> named,
      List<AtColumn> shown) {}

  private final RowIds ids;
  private final Condition condition;
  private final List<Map<String, Object>> found;
  private final List<Map<String, Object>> rows;
  private final Long most;
  private final boolean dryRun;
  private final Set<AtColumn> known;
  private final List<Map<String, Object>> excluded;
  private boolean loaded;

  private QueryRows(
      RowIds ids,
      Condition condition,
      List<Map<String, Object>> found,
      List<Map<String, Object>> rows,
      Long most,
      boolean dryRun,
      List<AtColumn> key,
      List<Map<String, Object>> excluded) {
    this.excluded = excluded;
    this.ids = ids;
    this.condition = condition;
    this.found = found;
    this.rows = rows;
    this.most = most;
    this.dryRun = dryRun;
    this.known = new HashSet<>(key);
  }

  static QueryRows of(Ask ask, Object raw) {
    TableActions on = ask.on;
    AtTable table = on.table;
    String action = ask.action;
    Map<String, Object> query = check(action, raw);
    long most =
        query.get("maxRows") instanceof Number own
            ? (long) Math.min(ask.most, own.doubleValue())
            : ask.most;
    String text = (String) query.get("q");
    TextSearch.Search search =
        on.query.search(action, text.startsWith("?") ? text.substring(1) : text, ask.reads);
    List<Map<String, Object>> excluded =
        query.get("exclude") == null
            ? List.of()
            : on.ids.many(query.get("exclude"), ask.maxExcluded, ask.reads, ask.named);
    on.source.gate.values(search.filter());
    Map<String, Object> others = on.ids.none(excluded);
    if (others != null) {
      on.source.gate.values(others);
    }
    Condition condition =
        on.source.found(
            search,
            on.source
                .where(search.filter(), ask.reads, null)
                .and(ask.within)
                .and(on.source.where(others, ReadRules.ALL, null)));
    List<AtColumn> columns = table.columns(ask.key);
    Map<String, Object> sort = new LinkedHashMap<>();
    ask.key.forEach(field -> sort.put(field, 1));
    List<Sorting.Key> order = on.source.sorting.orderBy(Map.of("$sort", sort));
    List<Map<String, Object>> rows =
        search.blank()
            ? List.of()
            : on.source
                .find(
                    RowSource.with(columns, ask.shown), List.of(), condition, order, most + 1, null)
                .rows();
    if (rows.size() > most) {
      throw RequestException.badTarget(
          action,
          "TARGET_TOO_LARGE",
          "The query matches more than " + most + " rows",
          Map.of("cap", most));
    }
    if (query.get("expectCount") instanceof Number expected
        && expected.doubleValue() != rows.size()) {
      throw RequestException.badTarget(
          action,
          "TARGET_CHANGED",
          "The query now matches " + rows.size() + " rows (expected " + expected.longValue() + ")",
          Map.of("matched", rows.size()));
    }
    List<Map<String, Object>> found = new ArrayList<>(rows.size());
    rows.forEach(row -> found.add(RowIds.key(row, ask.key)));
    return new QueryRows(
        on.ids,
        condition,
        found,
        rows,
        // (one id is one row, unless it is by other fields)
        ask.named.isEmpty() ? Long.valueOf(most + 1) : null,
        Boolean.TRUE.equals(query.get("dryRun")),
        columns,
        excluded);
  }

  private static Map<String, Object> check(String action, Object raw) {
    if (!(raw instanceof Map)) {
      throw invalid(action, "`query` must be an object { q, exclude?, expectCount?, … }");
    }
    Map<String, Object> query = Values.object(raw);
    for (String key : query.keySet()) {
      if (!KEYS.contains(key)) {
        throw invalid(action, "Unknown query target key \"" + key + "\"");
      }
    }
    if (!(query.get("q") instanceof String)) {
      throw invalid(action, "`query.q` must be a string");
    }
    if (query.containsKey("exclude") && !(query.get("exclude") instanceof List)) {
      throw invalid(action, "`query.exclude` must be an array of identifier objects");
    }
    if (query.containsKey("expectCount") && !whole(query.get("expectCount"), 0)) {
      throw invalid(action, "`query.expectCount` must be a non-negative integer");
    }
    if (query.containsKey("maxRows") && !whole(query.get("maxRows"), 1)) {
      throw invalid(action, "`query.maxRows` must be a positive integer");
    }
    if (query.containsKey("dryRun") && !(query.get("dryRun") instanceof Boolean)) {
      throw invalid(action, "`query.dryRun` must be a boolean");
    }
    return query;
  }

  private static boolean whole(Object value, int least) {
    return value instanceof Number n && Numbers.isIntegral(n) && n.doubleValue() >= least;
  }

  static RequestException invalid(String action, String message) {
    return RequestException.badTarget(action, "TARGET_INVALID", message, Map.of());
  }

  /** The ids of the rows that matched, in their order. */
  List<Map<String, Object>> ids() {
    return found;
  }

  /** The rows with what was to be shown of them. */
  List<Map<String, Object>> rows() {
    return rows;
  }

  /** The ids the client left out. */
  List<Map<String, Object>> excluded() {
    return excluded;
  }

  boolean dryRun() {
    return dryRun;
  }

  /**
   * Some of the rows, null where one does not match any more. The first ones were found just now and
   * are not checked again; the others are, as the handler may have been at work for long.
   */
  List<Map<String, Object>> load(List<Map<String, Object>> some, List<AtColumn> columns) {
    boolean first = !loaded;
    loaded = true;
    if (first && known.containsAll(columns)) {
      return some;
    }
    return ids.find(some, first ? Condition.ALL : condition, columns, most);
  }
}
