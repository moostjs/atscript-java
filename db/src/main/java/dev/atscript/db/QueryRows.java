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

  private final RowIds ids;
  private final Sql condition;
  private final List<Map<String, Object>> found;
  private final long most;
  private final boolean dryRun;
  private final Set<AtColumn> known;
  private boolean loaded;

  private QueryRows(
      RowIds ids,
      Sql condition,
      List<Map<String, Object>> found,
      long most,
      boolean dryRun,
      List<AtColumn> key) {
    this.ids = ids;
    this.condition = condition;
    this.found = found;
    this.most = most;
    this.dryRun = dryRun;
    this.known = new HashSet<>(key);
  }

  static QueryRows of(ActionRun run, Object raw, boolean withIds) {
    TableAction action = run.action;
    AtTable table = run.on.table;
    if (withIds) {
      throw invalid(action, "`ids` and `query` cannot be combined");
    }
    if (action.queryTarget == null) {
      throw invalid(action, "Action \"" + action.name + "\" does not accept a query target");
    }
    Map<String, Object> query = check(action, raw);
    long most =
        query.get("maxRows") instanceof Number own
            ? (long) Math.min(action.maxRows(), own.doubleValue())
            : action.maxRows();
    String text = (String) query.get("q");
    TextSearch.Search search =
        run.on.query.search(
            action.name, text.startsWith("?") ? text.substring(1) : text, run.reads());
    List<Map<String, Object>> excluded =
        query.get("exclude") == null
            ? List.of()
            : run.on.ids.many(query.get("exclude"), action.maxIds, run.reads());
    run.on.source.gate.values(search.filter());
    Map<String, Object> others = run.on.ids.none(excluded);
    if (others != null) {
      run.on.source.gate.values(others);
    }
    Sql condition =
        search.within(
            FilterSql.where(table, search.filter(), run.reads(), null)
                .and(run.overlay())
                .and(FilterSql.where(table, others)));
    List<String> key = table.preferredId().isEmpty() ? table.primaryKey() : table.preferredId();
    List<AtColumn> columns = table.columns(key);
    Map<String, Object> sort = new LinkedHashMap<>();
    key.forEach(field -> sort.put(field, 1));
    String order = run.on.source.sorting.orderBy(Map.of("$sort", sort));
    List<Map<String, Object>> rows =
        search.blank()
            ? List.of()
            : run.on.source.find(columns, List.of(), condition, order, most + 1, null).rows();
    if (rows.size() > most) {
      throw RequestException.badTarget(
          action.name,
          "TARGET_TOO_LARGE",
          "The query matches more than " + most + " rows",
          Map.of("cap", most));
    }
    if (query.get("expectCount") instanceof Number expected
        && expected.doubleValue() != rows.size()) {
      throw RequestException.badTarget(
          action.name,
          "TARGET_CHANGED",
          "The query now matches " + rows.size() + " rows (expected " + expected.longValue() + ")",
          Map.of("matched", rows.size()));
    }
    List<Map<String, Object>> found = new ArrayList<>(rows.size());
    rows.forEach(row -> found.add(RowIds.key(row, key)));
    return new QueryRows(
        run.on.ids, condition, found, most, Boolean.TRUE.equals(query.get("dryRun")), columns);
  }

  private static Map<String, Object> check(TableAction action, Object raw) {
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

  private static RequestException invalid(TableAction action, String message) {
    return RequestException.badTarget(action.name, "TARGET_INVALID", message, Map.of());
  }

  /** The ids of the rows that matched, in their order. */
  List<Map<String, Object>> ids() {
    return found;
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
    return ids.find(some, first ? Sql.ALWAYS : condition, columns, most + 1);
  }
}
