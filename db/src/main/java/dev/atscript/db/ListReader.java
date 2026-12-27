package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.Validator;
import dev.atscript.db.TableReader.Request;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * Answers the read requests a client sends to choose from a fixed list of values, as {@link
 * TableReader} does for a table: {@code /query}, {@code /pages}, {@code /one} and {@code /meta}.
 *
 * <p>Clients filter, sort and select by the fields of the model themselves, not by those inside of
 * them. {@code $search} finds texts that hold the term, in any case: in the fields marked {@code
 * @ui.dict.searchable}, or in all where none is.
 *
 * <p>Every method throws {@link RequestException} for a request that is refused.
 */
public final class ListReader {
  private static final Set<String> NOT_FOR_LISTS = Set.of("groupBy", "rowOrder", "from", "snippet");

  private final AtNode type;
  private final Map<String, AtNode> fields = new LinkedHashMap<>();
  private final Set<String> exact = new HashSet<>();
  private final List<String> searched;

  /** Deeper than this no object is looked into for numbers kept as text. */
  private static final int MOST_INSIDE = 8;

  /** The field that identifies a row, or null. */
  private final String key;

  private final List<Map<String, Object>> rows;
  private final Map<String, Map<String, Object>> byKey = new HashMap<>();

  /** The texts a search looks through in lower case, by field, in the order of the rows. */
  private final Map<String, String[]> texts = new HashMap<>();

  /**
   * @throws IllegalArgumentException for a type that has no fields, or rows with the same key
   */
  public ListReader(AtNode type, List<? extends AtModel> rows) {
    if (type.type().propNames().isEmpty()) {
      throw new IllegalArgumentException(type.id() + " has no fields");
    }
    if (type.served() == null) {
      throw new IllegalArgumentException(
          type.id() + " was generated without @atscript/db: clients could not be told its fields");
    }
    this.type = type;
    List<String> strings = new ArrayList<>();
    List<String> marked = new ArrayList<>();
    String id = null;
    for (String name : type.type().propNames()) {
      AtNode field = type.prop(name);
      fields.put(name, field);
      if (id == null && field.meta("meta.id") != null) {
        id = name;
      }
      String kind = field.type().designType();
      if ("string".equals(kind)) {
        strings.add(name);
      } else if ("decimal".equals(kind) || "long".equals(kind)) {
        exact.add(name);
      }
      exactInside(field, name, 0);
      if (field.meta("ui.dict.searchable") != null) {
        marked.add(name);
      }
    }
    this.key = id;
    this.searched = marked.isEmpty() ? strings : marked;
    this.rows = rows.stream().map(row -> Values.object(row.toMap())).toList();
    for (Map<String, Object> row : this.rows) {
      if (id != null && byKey.put(text(row.get(id)), row) != null) {
        throw new IllegalArgumentException(
            "Two rows of " + type.id() + " have the " + id + " " + row.get(id));
      }
    }
    for (String name : searched) {
      texts.put(
          name,
          this.rows.stream()
              .map(row -> row.get(name) instanceof String text ? text.toLowerCase(Locale.ROOT) : null)
              .toArray(String[]::new));
    }
  }

  public AtNode type() {
    return type;
  }

  /**
   * What a client may keep of the rows for the time without a network: {@code "seen"}, {@code "all"},
   * or null for nothing.
   */
  public String offline() {
    return Offline.of(type, key != null);
  }

  /** (a condition of the rules may be about a number inside an object) */
  private void exactInside(AtNode field, String path, int depth) {
    AtNode of = field.type().of() == null ? field : field.type().of();
    if (depth > MOST_INSIDE) {
      return;
    }
    for (String name : of.type().propNames()) {
      AtNode inner = of.prop(name);
      String kind = inner.type().designType();
      if ("decimal".equals(kind) || "long".equals(kind)) {
        exact.add(path + "." + name);
      }
      exactInside(inner, path + "." + name, depth + 1);
    }
  }

  private static String text(Object value) {
    return JsValues.string(value);
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /** {@code GET /query}: the rows. */
  public List<Map<String, Object>> query(String query, ReadRules rules) {
    Request request = checked(query, TableReader.QUERY, QueryKind.QUERY, rules);
    List<Map<String, Object>> found = found(request, rules, request.controls().get("$sort"));
    Long skip = TableReader.row(request.controls(), "$skip");
    Long limit = TableReader.row(request.controls(), "$limit");
    return page(found, skip == null ? 0 : skip, limit == null ? Long.MAX_VALUE : limit, request, rules);
  }

  /**
   * {@code GET /pages}: {@code {data, page, itemsPerPage, pages, count}}. Without a {@code $sort}
   * the rows come in the order of their key.
   */
  public Map<String, Object> pages(String query, ReadRules rules) {
    Request request = checked(query, TableReader.PAGES, QueryKind.PAGES, rules);
    Map<String, Object> controls = request.controls();
    double page = Math.max(TableReader.numberOf(controls.get("$page"), 1), 1);
    double size =
        Math.max(TableReader.numberOf(controls.get("$size"), TableReader.DEFAULT_PAGE_SIZE), 1);
    long limit = TableReader.safe("$limit", size);
    long skip = TableReader.safe("$skip", (page - 1) * size);
    Object sort = controls.get("$sort");
    if (key != null
        && !(sort instanceof Map<?, ?> given && !given.isEmpty())
        && !searches(controls)) {
      sort = Map.of(key, 1L);
    }
    List<Map<String, Object>> found = found(request, rules, sort);
    return TableReader.page(
        page(found, skip, limit, request, rules), page, limit, skip, found::size);
  }

  /** {@code GET /one/:id}. */
  public Map<String, Object> one(String id, ReadRules rules) {
    Map<String, Object> row = byKey.get(id);
    if (row == null || !scope(rules).test(row)) {
      throw RequestException.notFound();
    }
    return selected(row, null, rules);
  }

  /** {@code GET /one?field=value}; {@code parameters} gives those of the request, or null. */
  public Map<String, Object> one(UnaryOperator<String> parameters, ReadRules rules) {
    if (key == null) {
      throw RequestException.invalidQuery("", "No primary key (@meta.id) on value-help interface");
    }
    String id = parameters.apply(key);
    if (id == null) {
      throw RequestException.invalidQuery(key, "Missing PK field \"" + key + "\"");
    }
    return one(id, rules);
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  private Request checked(String query, Validator controls, QueryKind kind, ReadRules rules) {
    Request request = TableReader.checked(TableReader.parsed(query), controls);
    TableReader.allow(kind, request.controls(), rules);
    for (String path : request.insights().keySet()) {
      if (!path.equals("*") && !visible(path, rules)) {
        throw RequestException.unknownField(path);
      }
    }
    if (request.controls().containsKey("$snippet")) {
      throw RequestException.badRequest(
          "$snippet",
          "$snippet needs the database's text search — a value-help source has none",
          "NOT_SUPPORTED",
          null);
    }
    return request;
  }

  private boolean visible(String path, ReadRules rules) {
    return fields.containsKey(path) && rules.visible(path);
  }

  private static boolean searches(Map<String, Object> controls) {
    return controls.get("$search") instanceof String term && !term.isEmpty();
  }

  private Predicate<Map<String, Object>> scope(ReadRules rules) {
    Map<String, Object> scope = rules.scope();
    return scope == null ? row -> true : RowFilter.of(JavaValues.filter(type, scope), exact);
  }

  /** The rows a request is for, in their order. */
  private List<Map<String, Object>> found(Request request, ReadRules rules, Object sort) {
    Predicate<Map<String, Object>> filter =
        scope(rules).and(RowFilter.of(request.filter(), exact));
    List<Map<String, Object>> out;
    if (searches(request.controls())) {
      String term = ((String) request.controls().get("$search")).toLowerCase(Locale.ROOT);
      List<String[]> columns =
          searched.stream().filter(name -> visible(name, rules)).map(texts::get).toList();
      out =
          IntStream.range(0, rows.size())
              .filter(
                  i -> columns.stream().anyMatch(text -> text[i] != null && text[i].contains(term)))
              .mapToObj(rows::get)
              .filter(filter)
              .collect(Collectors.toCollection(ArrayList::new));
    } else {
      out = rows.stream().filter(filter).collect(Collectors.toCollection(ArrayList::new));
    }
    if (sort instanceof Map<?, ?> given && !given.isEmpty()) {
      out.sort(order(given, request.controls().get("$nulls")));
    }
    return out;
  }

  // ── Order ─────────────────────────────────────────────────────────────────

  private Comparator<Map<String, Object>> order(Map<?, ?> sort, Object nulls) {
    Comparator<Map<String, Object>> out = null;
    for (Map.Entry<?, ?> entry : sort.entrySet()) {
      String name = (String) entry.getKey();
      boolean descending = entry.getValue() instanceof Number way && way.intValue() < 0;
      Object place = nulls instanceof Map<?, ?> places ? places.get(name) : null;
      // (nothing is less than any value, unless a place is asked for)
      boolean first = place == null ? !descending : place.equals("first");
      Comparator<Object> values = exact.contains(name) ? ListReader::byNumber : ListReader::byValue;
      Comparator<Object> way = descending ? values.reversed() : values;
      Comparator<Object> whole = first ? Comparator.nullsFirst(way) : Comparator.nullsLast(way);
      Comparator<Map<String, Object>> by = (a, b) -> whole.compare(a.get(name), b.get(name));
      out = out == null ? by : out.thenComparing(by);
    }
    return out;
  }

  private static int byNumber(Object a, Object b) {
    var x = RowFilter.exact(a);
    var y = RowFilter.exact(b);
    return x == null || y == null ? byValue(a, b) : x.compareTo(y);
  }

  /** Numbers, then the rest by its text: a field of several kinds must have one order too. */
  private static int byValue(Object a, Object b) {
    if (isNumber(a) && isNumber(b)) {
      double x = Numbers.ofJs(a);
      double y = Numbers.ofJs(b);
      return x < y ? -1 : x > y ? 1 : 0;
    }
    return isNumber(a) ? -1 : isNumber(b) ? 1 : text(a).compareTo(text(b));
  }

  private static boolean isNumber(Object value) {
    return value instanceof Number || value instanceof Boolean;
  }

  // ── Rows as clients get them ──────────────────────────────────────────────

  private List<Map<String, Object>> page(
      List<Map<String, Object>> found, long skip, long limit, Request request, ReadRules rules) {
    Object select = request.controls().get("$select");
    return found.stream().skip(skip).limit(limit).map(row -> selected(row, select, rules)).toList();
  }

  private Map<String, Object> selected(Map<String, Object> row, Object select, ReadRules rules) {
    if (select == null && rules == ReadRules.ALL) {
      return row;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    if (select instanceof List<?> names && !names.isEmpty()) {
      names.forEach(name -> copy(row, (String) name, out));
    } else if (select instanceof Map<?, ?> flags && !flags.isEmpty()) {
      // (what is named first says whether fields are chosen or left out)
      boolean chosen = !Values.same(flags.values().iterator().next(), 0L);
      for (String name : chosen ? List.copyOf(names(flags)) : fields.keySet()) {
        if (chosen ? !Values.same(flags.get(name), 0L) : !flags.containsKey(name)) {
          copy(row, name, out);
        }
      }
    } else {
      fields.keySet().forEach(name -> copy(row, name, out));
    }
    return rules == ReadRules.ALL ? out : shown(out, "", rules);
  }

  /** What the rules show of an object, and of those in it. */
  private static Map<String, Object> shown(
      Map<String, Object> object, String prefix, ReadRules rules) {
    Map<String, Object> out = new LinkedHashMap<>();
    object.forEach(
        (name, value) -> {
          if (rules.visible(prefix + name)) {
            out.put(name, shownIn(value, prefix + name + ".", rules));
          }
        });
    return out;
  }

  private static Object shownIn(Object value, String prefix, ReadRules rules) {
    if (value instanceof Map<?, ?> object) {
      return shown(Values.object(object), prefix, rules);
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>(list.size());
      list.forEach(one -> out.add(shownIn(one, prefix, rules)));
      return out;
    }
    return value;
  }

  private static List<String> names(Map<?, ?> flags) {
    return flags.keySet().stream().map(String.class::cast).toList();
  }

  private static void copy(Map<String, Object> row, String name, Map<String, Object> out) {
    if (row.containsKey(name)) {
      out.put(name, row.get(name));
    }
  }

  // ── What clients are told ─────────────────────────────────────────────────

  /**
   * {@code GET /meta}. {@code httpPath} is where the list is served, or null for a path others
   * cannot refer to; {@code paths} gives that of a table by the id of its type, or null.
   */
  public Map<String, Object> meta(String httpPath, ReadRules rules, UnaryOperator<String> paths) {
    Map<String, Object> out = new LinkedHashMap<>();
    List<String> keys = key == null || !visible(key, rules) ? List.of() : List.of(key);
    out.put("searchable", searched.stream().anyMatch(name -> visible(name, rules)));
    out.put("vectorSearchable", false);
    out.put("searchIndexes", List.of());
    out.put("primaryKeys", keys);
    out.put("preferredId", keys);
    out.put("relations", List.of());
    Map<String, Object> told = new LinkedHashMap<>();
    fields.forEach(
        (name, field) -> {
          if (rules.visible(name)) {
            Map<String, Object> one = new LinkedHashMap<>();
            one.put("sortable", field.meta("ui.dict.sortable") != null);
            one.put("filterable", field.meta("ui.dict.filterable") != null);
            if (Offline.ALL.equals(offline()) && searched.contains(name)) {
              one.put("searchable", true);
            }
            told.put(name, one);
          }
        });
    out.put("fields", told);
    out.put(
        "type",
        TableMeta.at(httpPath, TableMeta.located(served(rules), paths)));
    out.put("actions", List.of());
    out.put(
        "crud",
        Map.of(
            "query", controls(TableMeta.QUERY_CONTROLS),
            "pages", controls(TableMeta.PAGES_CONTROLS),
            "one", TableMeta.ONE_CONTROLS));
    if (offline() != null) {
      out.put("offline", offline());
    }
    return out;
  }

  private static List<String> controls(List<String> all) {
    return all.stream().filter(name -> !NOT_FOR_LISTS.contains(name)).toList();
  }

  private Map<String, Object> served(ReadRules rules) {
    Map<String, Object> out = new LinkedHashMap<>(Values.object(AtJson.parse(type.served())));
    if (rules != ReadRules.ALL) {
      out.put("type", told(out.get("type"), "", rules));
    }
    return out;
  }

  /** A part of a type as clients get it, without the fields the rules hide. */
  private static Object told(Object part, String prefix, ReadRules rules) {
    if (part instanceof List<?> list) {
      List<Object> out = new ArrayList<>(list.size());
      list.forEach(one -> out.add(told(one, prefix, rules)));
      return out;
    }
    if (!(part instanceof Map<?, ?>)) {
      return part;
    }
    Map<String, Object> out = new LinkedHashMap<>(Values.object(part));
    if (out.get("props") instanceof Map<?, ?> props) {
      Map<String, Object> left = new LinkedHashMap<>();
      props.forEach(
          (name, node) -> {
            if (rules.visible(prefix + name)) {
              left.put((String) name, told(node, prefix + name + ".", rules));
            }
          });
      out.put("props", left);
    }
    for (String inside : List.of("type", "of", "items")) {
      if (out.containsKey(inside)) {
        out.put(inside, told(out.get(inside), prefix, rules));
      }
    }
    return out;
  }
}
