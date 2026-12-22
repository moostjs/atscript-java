package dev.atscript.db;

import dev.atscript.AtGraph;
import dev.atscript.ValidationError;
import dev.atscript.Validator;
import dev.atscript.internal.JsValues;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Answers the read requests of a table: {@code /query}, {@code /pages} and {@code /one}. Takes the
 * query string as the client sent it, still encoded.
 *
 * <p>Every method throws {@link RequestException} for a request that is refused.
 */
public final class TableReader {
  private static final long DEFAULT_LIMIT = 1000;
  private static final long DEFAULT_PAGE_SIZE = 10;

  private static final Validator QUERY = controls("QueryControls");
  private static final Validator PAGES = controls("PagesControls");
  private static final Validator ONE = controls("OneControls");

  /** {@code $limit=} and {@code $skip=} without a value: not given. */
  private static final Pattern EMPTY_COUNT =
      Pattern.compile("(^|[&(])(?:\\$|%24)(?:limit|skip)=(?=[&)]|$)");

  private final AtTable table;
  private final Database database;
  private final FieldGate gate;
  private final RowKeys keys;
  private final Selection selection;
  private final Sorting sorting;
  private final String from;

  /**
   * @throws IllegalArgumentException for a table with fields this version cannot read
   */
  public TableReader(AtTable table, Database database) {
    for (AtColumn column : table.columns().values()) {
      if (column.encrypted()) {
        throw new IllegalArgumentException(
            table.name() + "." + column.path() + ": @db.encrypted fields cannot be read yet");
      }
    }
    if (!table.hostFields().isEmpty()) {
      throw new IllegalArgumentException(
          table.name() + "." + table.hostFields().get(0)
              + ": @db.compute.host fields cannot be read yet");
    }
    for (String path : table.preferredId()) {
      AtColumn column = table.columns().get(path);
      if (column != null && column.writeOnly()) {
        throw new IllegalArgumentException(
            "\"" + path + "\" identifies the rows of \"" + table.name()
                + "\", so it cannot be @db.writeOnly: every response would reveal it");
      }
    }
    this.table = table;
    this.database = database;
    this.gate = new FieldGate(table);
    this.keys = new RowKeys(table);
    this.selection = new Selection(table);
    this.sorting = new Sorting(table);
    this.from =
        " FROM "
            + (table.schema() == null ? "" : Sql.quote(table.schema()) + ".")
            + Sql.quote(table.name())
            + " WHERE ";
  }

  private static Validator controls(String name) {
    return AtGraph.load(TableReader.class, "controls.json").type("controls.as", name).validator();
  }

  public AtTable table() {
    return table;
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /** {@code GET /query}: the rows, a List; with {@code $count} their number, a Long. */
  public Object query(String query, ReadRules rules) {
    Request request = parse(query, QUERY, "Aggregate queries are not supported");
    check(request, rules);
    Map<String, Object> controls = request.controls;
    if (Boolean.TRUE.equals(controls.get("$count"))) {
      selection.columns(controls.get("$select"), rules);
      row(controls, "$limit");
      row(controls, "$skip");
      checkValues(request.filter);
      return database.count(count(where(request.filter, rules)));
    }
    List<AtColumn> columns = selection.columns(controls.get("$select"), rules);
    Long limit = controls.get("$limit") == null ? Long.valueOf(DEFAULT_LIMIT) : row(controls, "$limit");
    if (limit == 0) {
      return List.of();
    }
    Long skip = row(controls, "$skip");
    checkValues(request.filter);
    return rows(columns, where(request.filter, rules), sorting.orderBy(controls), limit, skip);
  }

  /**
   * {@code GET /pages}: {@code {data, page, itemsPerPage, pages, count}}. Without a {@code $sort} the
   * rows come in the order of the primary key.
   */
  public Map<String, Object> pages(String query, ReadRules rules) {
    Request request = parse(query, PAGES, "Aggregate queries are only valid on /query");
    check(request, rules);
    Map<String, Object> controls = request.controls;
    List<AtColumn> columns = selection.columns(controls.get("$select"), rules);
    double page = Math.max(numberOf(controls.get("$page"), 1), 1);
    double size = Math.max(numberOf(controls.get("$size"), DEFAULT_PAGE_SIZE), 1);
    long limit = safe("$limit", size);
    long skip = safe("$skip", (page - 1) * size);
    checkValues(request.filter);
    Sql where = where(request.filter, rules);
    List<Map<String, Object>> data =
        rows(columns, where, sorting.pageOrder(controls), limit, skip);
    // (a page that is not full is the last one: it tells how many rows there are)
    boolean last = data.size() < limit && (skip == 0 || !data.isEmpty());
    long count = last ? skip + data.size() : database.count(count(where));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("page", (long) page);
    out.put("itemsPerPage", limit);
    out.put("pages", (count + limit - 1) / limit);
    out.put("count", count);
    return out;
  }

  /** {@code GET /one/<id>}: the row a single value addresses. {@code id} is decoded. */
  public Map<String, Object> one(String id, String query, ReadRules rules) {
    OneQuery parts = OneQuery.split(query);
    Request request = parse(parts.controls(), ONE, "Aggregate queries are only valid on /query");
    if (!parts.fields().isEmpty()) {
      throw RequestException.invalidQuery("", "Filtering is not allowed for \"one\" endpoint");
    }
    return one(request, keys.scalar(id, rules), rules);
  }

  /** {@code GET /one?a=1&b=2}: the row the fields of a primary key or unique index address. */
  public Map<String, Object> one(String query, ReadRules rules) {
    OneQuery parts = OneQuery.split(query);
    Map<String, String> fields = RowKeys.formFields(parts.fields());
    Request request = parse(parts.controls(), ONE, "Aggregate queries are only valid on /query");
    return one(request, keys.compound(fields, rules), rules);
  }

  private Map<String, Object> one(
      Request request, List<Map<String, Object>> keys, ReadRules rules) {
    check(request, rules);
    List<AtColumn> columns = selection.columns(request.controls.get("$select"), rules);
    for (Map<String, Object> key : keys) {
      checkValues(key);
      List<Map<String, Object>> found = rows(columns, where(key, rules), "", 1L, null);
      if (!found.isEmpty()) {
        return found.get(0);
      }
    }
    throw RequestException.notFound();
  }

  // ── Request ───────────────────────────────────────────────────────────────

  private record Request(Map<String, Object> filter, Map<String, Object> controls) {}

  @SuppressWarnings("unchecked")
  private static Request parse(String query, Validator validator, String aggregates) {
    Map<String, Object> parsed;
    try {
      parsed =
          QueryUrl.parseUrl(
              query == null ? "" : EMPTY_COUNT.matcher(query).replaceAll("$1"));
    } catch (QuerySyntaxException e) {
      throw RequestException.invalidQuery("", "Malformed query string: " + e.getMessage());
    }
    Map<String, Object> controls = (Map<String, Object>) parsed.get("controls");
    if (controls.get("$actions") instanceof String text) {
      controls.put("$actions", text.isEmpty() || text.equals("true") || text.equals("1"));
    }
    boolean computed =
        controls.get("$select") instanceof List<?> select
            && !select.stream().allMatch(String.class::isInstance);
    if (computed || controls.containsKey("$groupBy") || controls.containsKey("$from")) {
      throw RequestException.invalidQuery(
          controls.containsKey("$groupBy") ? "$groupBy" : "$select", aggregates);
    }
    List<ValidationError> errors = validator.validate(controls);
    if (!errors.isEmpty()) {
      throw RequestException.badControl(errors.get(0).message());
    }
    return new Request((Map<String, Object>) parsed.get("filter"), controls);
  }

  private void check(Request request, ReadRules rules) {
    gate.filter(request.filter, rules);
    Selection.checkMixed(request.controls.get("$select"));
    if (request.controls.get("$sort") instanceof Map<?, ?> sort) {
      sort.keySet().forEach(path -> gate.sort((String) path, rules));
    }
    Object select = request.controls.get("$select");
    if (select instanceof List<?> paths) {
      paths.forEach(path -> gate.select((String) path, rules));
    } else if (select instanceof Map<?, ?> flags) {
      flags.keySet().forEach(path -> gate.select((String) path, rules));
    }
  }

  private void checkValues(Map<String, Object> filter) {
    FieldGate.eachField(
        filter,
        (path, value) -> {
          AtColumn column = table.columns().get(path);
          if (column != null) {
            column.kinds().check(path, value);
          }
        });
  }

  /** A count of rows a control gives, or null. */
  private static Long row(Map<String, Object> controls, String name) {
    return controls.get(name) instanceof Number n ? safe(name, n.doubleValue()) : null;
  }

  private static long safe(String name, double n) {
    if (n > Numbers.MAX_SAFE) {
      throw RequestException.invalidQuery(
          name, name + " must be an integer from 0, got " + JsValues.number(n));
    }
    return (long) n;
  }

  private static double numberOf(Object digits, double otherwise) {
    return digits instanceof String text && !text.isEmpty() ? Double.parseDouble(text) : otherwise;
  }

  // ── SQL ───────────────────────────────────────────────────────────────────

  private Sql where(Map<String, Object> filter, ReadRules rules) {
    Map<String, Object> scope = rules.scope();
    if (scope == null || scope.isEmpty()) {
      return FilterSql.where(table, filter);
    }
    checkValues(scope);
    return FilterSql.where(
        table, filter.isEmpty() ? scope : Map.of("$and", List.of(filter, scope)));
  }

  private Sql count(Sql where) {
    return new Sql("SELECT COUNT(*) as cnt" + from + where.text(), where.params());
  }

  private List<Map<String, Object>> rows(
      List<AtColumn> columns, Sql where, String orderBy, Long limit, Long skip) {
    if (columns.isEmpty()) {
      throw RequestException.invalidQuery("$select", "it excludes every field");
    }
    StringBuilder text = new StringBuilder("SELECT ");
    for (int i = 0; i < columns.size(); i++) {
      text.append(i > 0 ? ", " : "").append(Sql.quote(columns.get(i).name()));
    }
    text.append(from).append(where.text()).append(orderBy).append(" LIMIT ?");
    List<Object> params = new ArrayList<>(where.params());
    params.add(limit);
    if (skip != null) {
      text.append(" OFFSET ?");
      params.add(skip);
    }
    List<Object[]> cells = database.select(new Sql(text.toString(), params), columns);
    return cells.isEmpty() ? List.of() : RowPlan.rows(new RowPlan(table, columns), cells);
  }
}
