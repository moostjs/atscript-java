package dev.atscript.db;

import dev.atscript.AtGraph;
import dev.atscript.ValidationError;
import dev.atscript.Validator;
import dev.atscript.db.FieldGate.At;
import dev.atscript.db.GeoSearch.Near;
import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.HostFields.Selected;
import dev.atscript.db.RelationReader.Load;
import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.db.RowIdUse.Purpose;
import dev.atscript.db.RowSource.Page;
import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Search;
import dev.atscript.internal.JsValues;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Answers the read requests of a table: {@code /query}, {@code /pages} and {@code /one}. Takes the
 * query string as the client sent it, still encoded.
 *
 * <p>Every method throws {@link RequestException} for a request that is refused.
 */
public final class TableReader {
  private static final long DEFAULT_LIMIT = 1000;
  static final long DEFAULT_PAGE_SIZE = 10;

  static final Validator QUERY = controls("QueryControls");
  static final Validator PAGES = controls("PagesControls");
  private static final Validator ONE = controls("OneControls");
  private static final Validator GEO = controls("GeoControls");

  /** {@code $limit=} and {@code $skip=} without a value: not given. */
  private static final Pattern EMPTY_COUNT =
      Pattern.compile("(^|[&(])(?:\\$|%24)(?:limit|skip)=(?=[&)]|$)");

  /** Of an answer for nobody who may keep it. */
  private static final Consumer<String> UNTOLD = kept -> {};

  private static final Map<String, Boolean> RANK =
      Map.of("true", true, "1", true, "false", false, "0", false);

  private final AtTable table;
  private final RowSource source;
  private final RowKeys keys;
  private final RelationReader relations;
  private final TotalsReader totals;
  private final TableActions actions;
  private final Supplier<Embedding> embedding;
  private final HostValues host;
  private final Consumer<List<Map<String, Object>>> last;

  /**
   * @throws IllegalArgumentException for fields the application computes, or sealed ones without a key
   */
  public TableReader(AtTable table, Database database) {
    this(table, database, List.of());
  }

  /**
   * A reader that tells for each row which of {@code actions} it can have, when it is asked to.
   *
   * @throws IllegalArgumentException for a table that cannot be read like this, or for actions that
   *     do not fit it or each other
   */
  public TableReader(AtTable table, Database database, List<TableAction> actions) {
    this(table, database, actions, () -> null, null, null, null);
  }

  /**
   * {@code embedding} gives what searches by meaning need, or null for none; {@code host} computes
   * the fields of a view that the database has none of, and may be null where there are none; {@code
   * last} is given the rows of each response to add to them, or null; {@code ids} tells the ids rows
   * have now by those clients send, or null where ids do not change.
   *
   * @throws IllegalArgumentException for a table that cannot be read like this, or for actions that
   *     do not fit it or each other
   */
  public TableReader(
      AtTable table,
      Database database,
      List<TableAction> actions,
      Supplier<Embedding> embedding,
      HostValues host,
      Consumer<List<Map<String, Object>>> last,
      RowIdResolver ids) {
    this.last = last;
    this.embedding = embedding;
    this.host = host;
    String problem = FieldCipher.problem(table, database);
    if (problem == null && host == null && !table.host().names().isEmpty()) {
      problem =
          table.name() + " declares @db.compute.host fields ("
              + String.join(", ", table.host().names()) + "), and nothing computes them";
    }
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
    this.keys = new RowKeys(table, ids);
    this.relations = new RelationReader(database);
    this.source = relations.source(table);
    this.totals = new TotalsReader(source);
    this.actions = new TableActions(source, keys, this::searchOf, actions);
  }

  /** Whether requests may search by meaning. (A table without such fields asks no database.) */
  public Meanings meanings() {
    return embedding.get() == null
        ? Meanings.NONE
        : table.vectors().exists() && table.dialect().vectors(source.database)
            ? Meanings.COMPARED
            : Meanings.UNCOMPARED;
  }

  private static Validator controls(String name) {
    return AtGraph.load(TableReader.class, "controls.json").type("controls.as", name).validator();
  }

  public AtTable table() {
    return table;
  }

  public TableActions actions() {
    return actions;
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /**
   * {@code GET /query}: the rows, a List; with {@code $count} their number, a Long. For a query that
   * groups rows or computes something of them, the totals.
   */
  public Object query(String query, ReadRules rules) {
    return query(query, rules, ActionRules.ALL);
  }

  /** {@link #query(String, ReadRules)}, listing the actions these rules allow. */
  public Object query(String query, ReadRules rules, ActionRules actionRules) {
    return query(query, rules, actionRules, UNTOLD);
  }

  /**
   * {@link #query(String, ReadRules, ActionRules)}; {@code offline} is told what
   * a client may keep of these rows, {@code "seen"} or {@code "all"}, and nothing when it may keep none.
   */
  public Object query(
      String query, ReadRules rules, ActionRules actionRules, Consumer<String> offline) {
    return query(parsed(query, rules), rules, actionRules, offline);
  }

  Object query(
      Map<String, Object> parsed,
      ReadRules rules,
      ActionRules actionRules,
      Consumer<String> offline) {
    Map<String, Object> asked = Values.object(parsed.get("controls"));
    if (TotalsReader.asked(asked)) {
      tell(offline, List.of());
      return totals.read(Values.object(parsed.get("filter")), asked, insights(parsed), rules);
    }
    totals.check(asked);
    // (groups by nothing, and nothing computed of them: rows)
    asked.remove("$groupBy");
    Request request = checked(parsed, QUERY, QueryKind.QUERY, rules);
    check(request, rules);
    tell(offline, request.with);
    Map<String, Object> controls = request.controls;
    TextSearch search = table.search();
    search.checkExcerpt(controls);
    Search found = search.of(source.database, request.filter, controls, rules);
    boolean count = Boolean.TRUE.equals(controls.get("$count"));
    if (VectorSearch.asked(controls)) {
      return nearest(request, found, rules, actionRules, count);
    }
    if (count) {
      source.selection.columns(controls.get("$select"), rules);
      row(controls, "$limit");
      row(controls, "$skip");
      source.values(request.filter);
      return found.blank() ? 0L : source.count(where(found, rules));
    }
    Selected columns = selected(request, rules);
    Long limit = controls.get("$limit") == null ? Long.valueOf(DEFAULT_LIMIT) : row(controls, "$limit");
    if (limit == 0) {
      return List.of();
    }
    Long skip = row(controls, "$skip");
    Excerpt excerpt = search.excerpt(found, controls);
    source.values(request.filter);
    return rows(
        columns,
        page(found, controls, source.sorting.orderBy(controls), excerpt, rules),
        limit,
        skip,
        rules,
        relations.plan(table, request.with, rules),
        listed(request, rules, actionRules));
  }

  /** The rows nearest in meaning, or their number. */
  private Object nearest(
      Request request, Search none, ReadRules rules, ActionRules actionRules, boolean count) {
    Map<String, Object> controls = request.controls;
    Selected columns = selected(request, rules);
    Long limit = controls.get("$limit") == null ? Long.valueOf(DEFAULT_LIMIT) : row(controls, "$limit");
    if (limit == 0) {
      return count ? (Object) 0L : List.of();
    }
    Long skip = row(controls, "$skip");
    table.search().excerpt(none, controls);
    source.values(request.filter);
    Ranking near = table.vectors().of(controls, embedding.get());
    Condition where = source.where(request.filter, rules);
    List<Key> order = source.sorting.orderBy(controls);
    return count
        ? (Object) source.count(where, near, limit)
        : loaded(
            columns,
            rules,
            relations.plan(table, request.with, rules),
            listed(request, rules, actionRules),
            keys -> source.near(columns.columns(), keys, where, near, order, limit, started(skip)));
  }

  /** (nothing left out is not worth telling the database) */
  private static Long started(Long skip) {
    return skip == null || skip == 0 ? null : skip;
  }

  /**
   * {@code GET /pages}: {@code {data, page, itemsPerPage, pages, count}}. Without a {@code $sort} the
   * rows come in the order of the primary key.
   */
  public Map<String, Object> pages(String query, ReadRules rules) {
    return pages(query, rules, ActionRules.ALL);
  }

  /** {@link #pages(String, ReadRules)}, listing the actions these rules allow. */
  public Map<String, Object> pages(String query, ReadRules rules, ActionRules actionRules) {
    return pages(query, rules, actionRules, UNTOLD);
  }

  /**
   * {@link #pages(String, ReadRules, ActionRules)}; {@code offline} is told what
   * a client may keep of these rows, {@code "seen"} or {@code "all"}, and nothing when it may keep none.
   */
  public Map<String, Object> pages(
      String query, ReadRules rules, ActionRules actionRules, Consumer<String> offline) {
    Map<String, Object> parsed = parsed(query, rules);
    totals.refuse(Values.object(parsed.get("controls")));
    Request request = checked(parsed, PAGES, QueryKind.PAGES, rules);
    check(request, rules);
    tell(offline, request.with);
    Map<String, Object> controls = request.controls;
    TextSearch search = table.search();
    search.checkExcerpt(controls);
    Search found = search.of(source.database, request.filter, controls, rules);
    Selected columns = selected(request, rules);
    double page = Math.max(numberOf(controls.get("$page"), 1), 1);
    double size = Math.max(numberOf(controls.get("$size"), DEFAULT_PAGE_SIZE), 1);
    long limit = safe("$limit", size);
    long skip = safe("$skip", (page - 1) * size);
    Excerpt excerpt = search.excerpt(found, controls);
    if (VectorSearch.asked(controls)) {
      source.values(request.filter);
      Ranking near = table.vectors().of(controls, embedding.get());
      Condition around = source.where(request.filter, rules);
      List<Key> order = source.sorting.orderBy(controls);
      List<Map<String, Object>> data =
          loaded(
              columns,
              rules,
              relations.plan(table, request.with, rules),
              listed(request, rules, actionRules),
              keys -> source.near(columns.columns(), keys, around, near, order, limit, started(skip)));
      return page(data, page, limit, skip, () -> source.count(around, near, skip + limit));
    }
    source.values(request.filter);
    List<Map<String, Object>> data =
        rows(
            columns,
            page(found, controls, source.sorting.pageOrder(controls), excerpt, rules),
            limit,
            skip,
            rules,
            relations.plan(table, request.with, rules),
            listed(request, rules, actionRules));
    return page(
        data, page, limit, skip, () -> found.blank() ? 0 : source.count(where(found, rules)));
  }

  static Map<String, Object> page(
      List<Map<String, Object>> data, double page, long limit, long skip, LongSupplier all) {
    // (a page that is not full is the last one: it tells how many rows there are)
    boolean last = data.size() < limit && (skip == 0 || !data.isEmpty());
    long count = last ? skip + data.size() : all.getAsLong();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("page", (long) page);
    out.put("itemsPerPage", limit);
    out.put("pages", (count + limit - 1) / limit);
    out.put("count", count);
    return out;
  }

  /**
   * {@code GET /geo}: the rows around {@code $center}, the nearest first, each with its {@code
   * $distance} in meters. A List; with {@code $page} or {@code $size} as {@link #pages}.
   */
  public Object geo(String query, ReadRules rules, ActionRules actionRules) {
    return geo(query, rules, actionRules, UNTOLD);
  }

  /**
   * {@link #geo(String, ReadRules, ActionRules)}; {@code offline} is told what
   * a client may keep of these rows, {@code "seen"} or {@code "all"}, and nothing when it may keep none.
   */
  public Object geo(
      String query, ReadRules rules, ActionRules actionRules, Consumer<String> offline) {
    Map<String, Object> parsed = parsed(query, rules);
    Map<String, Object> controls = Values.object(parsed.get("controls"));
    Point center = GeoSearch.center(controls.get("$center"));
    Double most = GeoSearch.meters(controls, "$maxDistance");
    Double least = GeoSearch.meters(controls, "$minDistance");
    totals.check(controls);
    Request request = checked(parsed, GEO, QueryKind.GEO, rules);
    check(request, rules);
    tell(offline, request.with);
    Selected columns = selected(request, rules);
    boolean paged = controls.containsKey("$page") || controls.containsKey("$size");
    if (!paged && controls.get("$limit") instanceof Number n && n.doubleValue() == 0) {
      return List.of();
    }
    String index = controls.get("$index") instanceof String name && !name.isEmpty() ? name : null;
    Near near =
        new Near(
            table.dialect(),
            table.geo().index(index, rules).column(),
            center,
            most,
            least,
            table.columns(table.primaryKey()));
    GeoSearch.check(center, "$center");
    double page = Math.max(numberOf(controls.get("$page"), 1), 1);
    double size = Math.max(numberOf(controls.get("$size"), DEFAULT_PAGE_SIZE), 1);
    Long asked = row(controls, "$limit");
    long limit = paged ? safe("$limit", size) : asked == null ? DEFAULT_LIMIT : asked;
    Long skip = paged ? Long.valueOf(safe("$skip", (page - 1) * size)) : row(controls, "$skip");
    source.values(request.filter);
    Condition where = source.where(request.filter, rules);
    List<Map<String, Object>> data =
        loaded(
            columns,
            rules,
            relations.plan(table, request.with, rules),
            listed(request, rules, actionRules),
            keys -> source.near(columns.columns(), keys, where, near, List.of(), limit, skip));
    return paged ? page(data, page, limit, skip, () -> source.count(where, near, Long.MAX_VALUE)) : data;
  }

  /** {@code GET /one/<id>}: the row a single value addresses. {@code id} is decoded. */
  public Map<String, Object> one(String id, String query, ReadRules rules) {
    return one(id, query, rules, ActionRules.ALL);
  }

  /** {@link #one(String, String, ReadRules)}, listing the actions these rules allow. */
  public Map<String, Object> one(
      String id, String query, ReadRules rules, ActionRules actionRules) {
    return one(id, query, rules, actionRules, UNTOLD);
  }

  /**
   * {@link #one(String, String, ReadRules, ActionRules)}; {@code offline} is told what
   * a client may keep of these rows, {@code "seen"} or {@code "all"}, and nothing when it may keep none.
   */
  public Map<String, Object> one(
      String id,
      String query,
      ReadRules rules,
      ActionRules actionRules,
      Consumer<String> offline) {
    OneQuery parts = OneQuery.split(query);
    Request request = ofOne(parts, rules);
    if (!parts.fields().isEmpty()) {
      throw RequestException.invalidQuery("", "Filtering is not allowed for \"one\" endpoint");
    }
    return one(request, keys.of(id, Purpose.ONE, rules), rules, actionRules, offline);
  }

  /** {@code GET /one?a=1&b=2}: the row the fields of a primary key or unique index address. */
  public Map<String, Object> one(String query, ReadRules rules) {
    return one(query, rules, ActionRules.ALL);
  }

  /** {@link #one(String, ReadRules)}, listing the actions these rules allow. */
  public Map<String, Object> one(String query, ReadRules rules, ActionRules actionRules) {
    return one(query, rules, actionRules, UNTOLD);
  }

  /**
   * {@link #one(String, ReadRules, ActionRules)}; {@code offline} is told what
   * a client may keep of these rows, {@code "seen"} or {@code "all"}, and nothing when it may keep none.
   */
  public Map<String, Object> one(
      String query, ReadRules rules, ActionRules actionRules, Consumer<String> offline) {
    OneQuery parts = OneQuery.split(query);
    Map<String, String> fields = RowKeys.formFields(parts.fields());
    Request request = ofOne(parts, rules);
    return one(request, keys.of(fields, Purpose.ONE, rules), rules, actionRules, offline);
  }

  /**
   * The row an insert gave this id, as {@code GET /one} would answer with it; null when these rules
   * do not show it. {@code id} is a value, or the fields of a key.
   */
  public Map<String, Object> inserted(Object id, ReadRules rules, ActionRules actionRules) {
    try {
      return one(
          ofOne(OneQuery.split(null), rules),
          keys.filters(RowKeys.texts(id), rules),
          rules,
          actionRules,
          UNTOLD);
    } catch (RequestException e) {
      return null;
    }
  }

  private Map<String, Object> one(
      Request request,
      List<Map<String, Object>> keys,
      ReadRules rules,
      ActionRules actionRules,
      Consumer<String> offline) {
    check(request, rules);
    tell(offline, request.with);
    Selected columns = selected(request, rules);
    List<Load> with = relations.plan(table, request.with, rules);
    RowActions listed = listed(request, rules, actionRules);
    Search none = table.search().of(source.database, Map.of(), Map.of(), rules);
    for (Map<String, Object> key : keys) {
      source.values(key);
      List<Map<String, Object>> found =
          rows(
              columns,
              new Page(none, source.where(key, rules), List.of(), false, null),
              1L,
              null,
              rules,
              with,
              listed);
      if (!found.isEmpty()) {
        return found.get(0);
      }
    }
    throw RequestException.notFound();
  }

  /** Tells what a client may keep of the rows of this table, with these related ones in them. */
  private void tell(Consumer<String> offline, List<With> with) {
    if (table.offline() != null && Offline.allows(table, with)) {
      offline.accept(table.offline());
    }
  }

  // ── Request ───────────────────────────────────────────────────────────────

  record Request(
      Map<String, Object> filter,
      Map<String, Object> controls,
      List<With> with,
      Map<String, Set<String>> insights) {}

  private static Map<String, Object> parse(String query) {
    Map<String, Object> out;
    try {
      out = QueryUrl.parseUrl(query);
    } catch (QuerySyntaxException e) {
      throw RequestException.invalidQuery("", "Malformed query string: " + e.getMessage());
    }
    QuerySize.check(out);
    return out;
  }

  /** The controls of a request for one row. Groups are nothing it knows, whatever is asked of them. */
  private Request ofOne(OneQuery parts, ReadRules rules) {
    Map<String, Object> parsed = parsed(parts.controls(), rules);
    Map<String, Object> controls = Values.object(parsed.get("controls"));
    totals.check(controls);
    return checked(parsed, ONE, QueryKind.ONE, rules);
  }

  static Map<String, Object> parsed(String query) {
    return parse(query == null ? "" : EMPTY_COUNT.matcher(query).replaceAll("$1"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Set<String>> insights(Map<String, Object> parsed) {
    return (Map<String, Set<String>>) parsed.get("insights");
  }

  private Request checked(
      Map<String, Object> parsed, Validator validator, QueryKind kind, ReadRules rules) {
    Request out = checked(parsed, validator);
    allow(kind, out.controls, rules);
    allowRelated(table, out.with, rules);
    return out;
  }

  private static void allowRelated(AtTable table, List<With> with, ReadRules rules) {
    if (rules == ReadRules.ALL) {
      return;
    }
    for (With entry : with) {
      AtTable.Relation relation = table.relationNamed(entry.name());
      if (relation != null && table.visible(entry.name(), rules)) {
        ReadRules inside = rules.related(entry.name());
        // (the rules see the relations inside too)
        Map<String, Object> controls = new LinkedHashMap<>(entry.controls());
        if (!entry.with().isEmpty()) {
          controls.put("$with", With.values(entry.with()));
        }
        allow(QueryKind.RELATED, controls, inside);
        controls.remove("$with");
        entry.controls().clear();
        entry.controls().putAll(controls);
        allowRelated(table.related(relation), entry.with(), inside);
      }
    }
  }

  /** A query, once the rules have seen the relations it uses. */
  private Map<String, Object> parsed(String query, ReadRules rules) {
    Map<String, Object> out = parsed(query);
    if (rules != ReadRules.ALL) {
      UsedRelations uses = new UsedRelations();
      uses.with(With.of(Values.object(out.get("controls")).get("$with")));
      uses.filter(Values.object(out.get("filter")));
      uses.tell(table, rules);
    }
    return out;
  }

  /** Lets the rules look at the controls of a request, which they may refuse or change. */
  static void allow(QueryKind kind, Map<String, Object> controls, ReadRules rules) {
    String refusal = rules.controls(kind, controls);
    if (refusal != null) {
      throw RequestException.badControl(kind == QueryKind.NESTED ? "$from" : "", refusal);
    }
  }

  static Request checked(Map<String, Object> parsed, Validator validator) {
    Map<String, Object> controls = Values.object(parsed.get("controls"));
    if (controls.get("$actions") instanceof String text) {
      controls.put("$actions", text.isEmpty() || text.equals("true") || text.equals("1"));
    }
    if (controls.get("$rank") instanceof String text && RANK.containsKey(text)) {
      controls.put("$rank", RANK.get(text));
    }
    List<With> with = With.of(controls.get("$with"));
    controls.computeIfPresent("$with", (key, given) -> With.values(with));
    List<ValidationError> errors = validator.validate(controls);
    if (!errors.isEmpty()) {
      ValidationError first = errors.get(0);
      throw RequestException.invalidQuery(
          first.path(),
          first.path().isEmpty() ? first.message() : first.path() + ": " + first.message());
    }
    return new Request(Values.object(parsed.get("filter")), controls, with, insights(parsed));
  }

  /**
   * The checked search of a query string that names the rows of an action: a filter and a term, and
   * nothing else.
   */
  private Search searchOf(String action, String query, ReadRules rules) {
    Map<String, Object> parsed = parse(query);
    Map<String, Object> controls = Values.object(parsed.get("controls"));
    for (Map.Entry<String, Object> control : controls.entrySet()) {
      if (!control.getKey().equals("$search") && !control.getKey().equals("$index")) {
        throw badTarget(
            action,
            "A query target takes a filter, $search and $index only — \"" + control.getKey()
                + "\" is not accepted");
      }
      if (!(control.getValue() instanceof String)) {
        throw badTarget(
            action,
            control.getKey().equals("$search")
                ? "$search must be a search term"
                : "$index must be an index name");
      }
    }
    allow(QueryKind.QUERY, controls, rules);
    Map<String, Object> filter = Values.object(parsed.get("filter"));
    if (rules != ReadRules.ALL) {
      UsedRelations uses = new UsedRelations();
      uses.filter(filter);
      uses.tell(table, rules);
    }
    check(new Request(filter, controls, List.of(), insights(parsed)), rules);
    Search search = table.search().of(source.database, filter, controls, rules);
    // (without it the action would be for every row)
    if (search.ignored()) {
      throw badTarget(action, "$search is not available here");
    }
    return search;
  }

  private static RequestException badTarget(String action, String message) {
    return RequestException.badTarget(action, "TARGET_INVALID", message, Map.of());
  }

  private void check(Request request, ReadRules rules) {
    RelationReader.checkNames(table, request.with, rules);
    source.gate.insights(request.insights, rules);
    relations.each(
        table,
        request.with,
        rules,
        (entry, target, path, inside) -> {
          At at = At.root().with(path);
          target.gate.sealed(entry.filter(), entry.controls(), at);
          target.gate.objects(entry.filter(), entry.controls(), at, inside);
        });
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
    table.search().check(request.controls, rules);
    table.vectors().check(request.controls, rules, embedding, source.database);
  }

  /** A count of rows a control gives, or null. */
  static Long row(Map<String, Object> controls, String name) {
    return controls.get(name) instanceof Number n ? safe(name, n.doubleValue()) : null;
  }

  static long safe(String name, double n) {
    if (n > Numbers.MAX_SAFE) {
      throw RequestException.invalidQuery(
          name, name + " must be an integer from 0, got " + JsValues.number(n));
    }
    return (long) n;
  }

  /** (rules may have put a number in place of the digits of the client) */
  static double numberOf(Object digits, double otherwise) {
    return digits instanceof Number n
        ? n.doubleValue()
        : digits instanceof String text && !text.isEmpty() ? Double.parseDouble(text) : otherwise;
  }

  // ── For the application ───────────────────────────────────────────────────

  /**
   * The rows a query of a client finds, for what the application is to do with them.
   *
   * @param query the query string of {@code /query}, without controls but {@code $search}; or an
   *     object of a client, {@code {q, exclude?, expectCount?, maxRows?}}
   * @param action the name of the action that is run, for clients to tell a refusal by; or an empty
   *     text
   * @return for each row its key, and what the options select
   */
  public List<Map<String, Object>> matching(
      Object query, Matching options, ReadRules rules, String action) {
    Object asked = query instanceof String text ? Map.of("q", text) : query;
    if (asked instanceof Map<?, ?> target && target.containsKey("dryRun")) {
      throw QueryRows.invalid(action, "Unknown query target key \"dryRun\"");
    }
    options.select.forEach(path -> source.gate.read(path, rules));
    List<String> key = table.preferredId().isEmpty() ? table.primaryKey() : table.preferredId();
    if (key.isEmpty()) {
      key = options.select;
      if (key.isEmpty()) {
        throw new IllegalArgumentException(
            table.name() + " has no key: say which fields to select of its rows");
      }
      key.forEach(path -> source.gate.sort(path, rules));
    }
    return QueryRows.of(
            new QueryRows.Ask(
                actions,
                action,
                options.most,
                options.most,
                rules,
                source.within(rules.scope()).and(source.within(options.within)),
                key,
                List.of(),
                options.select.isEmpty()
                    ? List.of()
                    : source.selection.columns(options.select, rules).columns()),
            asked)
        .rows();
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /** The actions to list for each row, or null when none are asked for or there are none. */
  private RowActions listed(Request request, ReadRules rules, ActionRules actionRules) {
    return Boolean.TRUE.equals(request.controls.get("$actions"))
        ? actions.listed(rules, actionRules)
        : null;
  }

  /** What clients get of each row. */
  private Selected selected(Request request, ReadRules rules) {
    Selected out = source.selection.columns(request.controls.get("$select"), rules);
    return Boolean.TRUE.equals(request.controls.get("$actions"))
        ? out.with(actions.kept(rules))
        : out;
  }

  private Condition where(Search search, ReadRules rules) {
    return source.found(search, source.where(search.filter(), rules));
  }

  /** {@code order} is that where the best rows of a search are not to come first. */
  private Page page(
      Search search,
      Map<String, Object> controls,
      List<Key> order,
      Excerpt excerpt,
      ReadRules rules) {
    boolean sorted = controls.get("$sort") instanceof Map<?, ?> sort && !sort.isEmpty();
    return new Page(
        search,
        source.where(search.filter(), rules),
        order,
        search.match() != null && !sorted,
        excerpt);
  }

  private List<Map<String, Object>> rows(
      Selected columns,
      Page page,
      Long limit,
      Long skip,
      ReadRules rules,
      List<Load> with,
      RowActions listed) {
    return loaded(
        columns,
        rules,
        with,
        listed,
        keys ->
            page.search().blank() ? null : source.find(columns.columns(), keys, page, limit, skip));
  }

  /** The rows {@code read} gives for the columns it is to read too, and what belongs to them. */
  private List<Map<String, Object>> loaded(
      Selected columns,
      ReadRules rules,
      List<Load> with,
      RowActions listed,
      Function<List<AtColumn>, RowSource.Found> read) {
    List<AtColumn> keys = RelationReader.keys(table, with);
    if (columns.columns().isEmpty() && columns.inputs().isEmpty() && keys.isEmpty()) {
      throw RequestException.invalidQuery("$select", "it excludes every field");
    }
    if (listed != null) {
      keys = Stream.concat(listed.columns().stream(), keys.stream()).toList();
    }
    RowSource.Found found =
        read.apply(
            columns.inputs().isEmpty()
                ? keys
                : Stream.concat(columns.inputs().stream(), keys.stream()).toList());
    if (found == null) {
      return List.of();
    }
    relations.load(found, with);
    if (listed != null) {
      listed.addTo(found);
    }
    HiddenObjects.leaveOut(found.rows(), table, rules, with);
    table.host().fill(found, columns, host);
    if (last != null && !found.rows().isEmpty()) {
      last.accept(found.rows());
    }
    return found.rows();
  }
}
