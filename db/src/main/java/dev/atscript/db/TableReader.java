package dev.atscript.db;

import dev.atscript.AtGraph;
import dev.atscript.ValidationError;
import dev.atscript.Validator;
import dev.atscript.db.FieldGate.At;
import dev.atscript.db.RelationReader.Load;
import dev.atscript.internal.JsValues;
import dev.atscript.query.Filters;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
  private final RowSource source;
  private final RowKeys keys;
  private final RelationReader relations;

  /**
   * @throws IllegalArgumentException for a table with fields this version cannot read
   */
  public TableReader(AtTable table, Database database) {
    String problem = RowSource.problem(table);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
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
    this.keys = new RowKeys(table);
    this.relations = new RelationReader(database);
    this.source = relations.source(table);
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
      source.selection.columns(controls.get("$select"), rules);
      row(controls, "$limit");
      row(controls, "$skip");
      source.gate.values(request.filter);
      return source.count(source.where(request.filter, rules));
    }
    List<AtColumn> columns = source.selection.columns(controls.get("$select"), rules);
    Long limit = controls.get("$limit") == null ? Long.valueOf(DEFAULT_LIMIT) : row(controls, "$limit");
    if (limit == 0) {
      return List.of();
    }
    Long skip = row(controls, "$skip");
    source.gate.values(request.filter);
    return rows(
        columns,
        source.where(request.filter, rules),
        source.sorting.orderBy(controls),
        limit,
        skip,
        relations.plan(table, request.with, rules));
  }

  /**
   * {@code GET /pages}: {@code {data, page, itemsPerPage, pages, count}}. Without a {@code $sort} the
   * rows come in the order of the primary key.
   */
  public Map<String, Object> pages(String query, ReadRules rules) {
    Request request = parse(query, PAGES, "Aggregate queries are only valid on /query");
    check(request, rules);
    Map<String, Object> controls = request.controls;
    List<AtColumn> columns = source.selection.columns(controls.get("$select"), rules);
    double page = Math.max(numberOf(controls.get("$page"), 1), 1);
    double size = Math.max(numberOf(controls.get("$size"), DEFAULT_PAGE_SIZE), 1);
    long limit = safe("$limit", size);
    long skip = safe("$skip", (page - 1) * size);
    source.gate.values(request.filter);
    Sql where = source.where(request.filter, rules);
    List<Map<String, Object>> data =
        rows(
            columns,
            where,
            source.sorting.pageOrder(controls),
            limit,
            skip,
            relations.plan(table, request.with, rules));
    // (a page that is not full is the last one: it tells how many rows there are)
    boolean last = data.size() < limit && (skip == 0 || !data.isEmpty());
    long count = last ? skip + data.size() : source.count(where);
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
    List<AtColumn> columns = source.selection.columns(request.controls.get("$select"), rules);
    List<Load> with = relations.plan(table, request.with, rules);
    for (Map<String, Object> key : keys) {
      source.gate.values(key);
      List<Map<String, Object>> found =
          rows(columns, source.where(key, rules), "", 1L, null, with);
      if (!found.isEmpty()) {
        return found.get(0);
      }
    }
    throw RequestException.notFound();
  }

  // ── Request ───────────────────────────────────────────────────────────────

  private record Request(
      Map<String, Object> filter,
      Map<String, Object> controls,
      List<With> with,
      Map<String, Set<String>> insights) {}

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
    List<With> with = With.of(controls.get("$with"));
    controls.computeIfPresent("$with", (key, given) -> With.values(with));
    List<ValidationError> errors = validator.validate(controls);
    if (!errors.isEmpty()) {
      throw RequestException.badControl(errors.get(0).message());
    }
    return new Request(
        (Map<String, Object>) parsed.get("filter"),
        controls,
        with,
        (Map<String, Set<String>>) parsed.get("insights"));
  }

  private void check(Request request, ReadRules rules) {
    RelationReader.checkNames(table, request.with, rules);
    checkRelated(request.insights, rules);
    relations.each(
        table,
        request.with,
        rules,
        (entry, target, path, inside) ->
            target.gate.sealed(entry.filter(), entry.controls(), At.root().with(path)));
    FieldGate gate = source.gate;
    At at = At.root();
    gate.filter(request.filter, at, rules);
    relations.each(
        table,
        request.with,
        rules,
        (entry, target, path, inside) ->
            target.gate.conditions(entry.filter(), at.with(path), inside));
    Object select = request.controls.get("$select");
    Selection.checkMixed(select);
    relations.each(
        table,
        request.with,
        rules,
        (entry, target, path, inside) -> Selection.checkMixed(entry.controls().get("$select")));
    if (request.controls.get("$sort") instanceof Map<?, ?> sort) {
      sort.keySet().forEach(path -> gate.sort((String) path, rules));
    }
    if (select instanceof List<?> paths) {
      paths.forEach(path -> gate.select((String) path, rules));
    } else if (select instanceof Map<?, ?> flags) {
      flags.keySet().forEach(path -> gate.select((String) path, rules));
    }
  }

  /** Refuses fields of related rows that do not exist or that the rules hide. */
  private void checkRelated(Map<String, Set<String>> insights, ReadRules rules) {
    insights.forEach(
        (path, ops) -> {
          if (ops.stream().anyMatch(Filters::isRelationOp)) {
            checkExists(path, rules);
          }
        });
    for (String path : insights.keySet()) {
      if (path.startsWith("$") || path.indexOf('.') > 0 && table.relation(path) != null) {
        checkExists(path, rules);
      }
    }
  }

  private void checkExists(String path, ReadRules rules) {
    if (!table.exists(path) || !table.visible(path, rules)) {
      throw RequestException.unknownField(path);
    }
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

  // ── Rows ──────────────────────────────────────────────────────────────────

  private List<Map<String, Object>> rows(
      List<AtColumn> columns, Sql where, String orderBy, Long limit, Long skip, List<Load> with) {
    List<AtColumn> keys = RelationReader.keys(table, with);
    if (columns.isEmpty() && keys.isEmpty()) {
      throw RequestException.invalidQuery("$select", "it excludes every field");
    }
    RowSource.Found found = source.find(columns, keys, where, orderBy, limit, skip);
    relations.load(found, with);
    return found.rows();
  }
}
