package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.stream.Stream;

/**
 * The actions of a table: lists them for clients and prepares their runs. Made with the {@link
 * TableReader} of the table.
 */
public final class TableActions {
  /** Checks the query that names the rows of an action. */
  interface Query {
    TextSearch.Search search(String action, String query, ReadRules rules);
  }

  final AtTable table;
  final RowSource source;
  final RowKeys keys;
  final RowIds ids;
  final Query query;
  private final Map<String, TableAction> actions = new LinkedHashMap<>();
  private final List<TableAction> ofRows;
  private final Map<String, AtNode> forms = new HashMap<>();

  /** The actions of other tables. (The table they are of may be made after this one.) */
  private volatile List<OfferedActions> offered = List.of();

  TableActions(RowSource source, RowKeys keys, Query query, List<TableAction> actions) {
    this.table = source.table;
    this.source = source;
    this.keys = keys;
    this.ids = new RowIds(source, keys);
    this.query = query;
    Set<TableAction.Level> defaults = EnumSet.noneOf(TableAction.Level.class);
    for (TableAction action : actions) {
      require(this.actions.put(action.name, action) == null, action, "is there twice");
      require(
          !action.shown.containsKey("default") || defaults.add(action.level),
          action,
          "is the second default one for " + action.level);
      require(
          action.path == null || action.level == TableAction.Level.TABLE || !table.rowIds().isEmpty(),
          action,
          "is for rows, and those of \"" + table.name() + "\" have no key");
      action.fields.forEach(path -> checkField(action, path));
      if (action.form != null && action.form.type() != null) {
        checkForm(action);
      }
    }
    this.ofRows =
        this.actions.values().stream()
            .filter(action -> action.level != TableAction.Level.TABLE)
            .toList();
  }

  /**
   * Offers the actions of other tables for the rows of theirs that this view shows. They are listed
   * after its own, and run by the endpoints of their tables.
   *
   * @throws IllegalArgumentException when the view cannot offer them
   */
  public void offer(List<ActionSource> sources) {
    Set<String> taken = new HashSet<>(actions.keySet());
    List<OfferedActions> out = new ArrayList<>();
    for (ActionSource source : sources) {
      out.add(new OfferedActions(this, source, taken));
    }
    offered = List.copyOf(out);
  }

  /** Whether it offers actions of other tables: those have rules of their own. */
  public boolean offersOthers() {
    return !offered.isEmpty();
  }

  TableAction get(String name) {
    return actions.get(name);
  }

  List<TableAction> ofRows() {
    return ofRows;
  }

  /** The names of the table's own actions for rows. */
  public List<String> names() {
    return ofRows.stream().map(action -> action.name).toList();
  }

  private void checkField(TableAction action, String path) {
    AtColumn around = table.columnAround(path);
    AtColumn column = table.columns().getOrDefault(path, around);
    require(
        column != null && table.exists(path) || !table.below(path).isEmpty(),
        action,
        "reads \"" + path + "\", which is no stored field of \"" + table.name() + "\"");
    require(
        table.writeOnly().stream()
            .noneMatch(sealed -> path.equals(sealed) || path.startsWith(sealed + ".")),
        action,
        "reads \"" + path + "\", which is @db.writeOnly");
  }

  private void checkForm(TableAction action) {
    AtNode type = action.form.type();
    AtNode known = forms.putIfAbsent(action.form.name(), type);
    require(known == null || known == type, action, "has another form of the name of one");
    require(
        type.served() != null || type.layout() != null,
        action,
        "has a form without what clients need: it is no interface, or its atscript.config names no"
            + " db");
  }

  private static void require(boolean met, TableAction action, String problem) {
    if (!met) {
      throw new IllegalArgumentException("Action \"" + action.name + "\" " + problem);
    }
  }

  /** The columns of the fields an action asks for, as far as it may see them. */
  static List<AtColumn> columns(
      AtTable table, TableAction action, ReadRules reads, ActionRules rules) {
    return columns(
        table,
        rules == ActionRules.ALL
            ? action.fields
            : action.fields.stream().filter(path -> rules.visible(action.name, path)).toList(),
        reads);
  }

  /** The columns of fields that the rules show. */
  static List<AtColumn> columns(AtTable table, List<String> paths, ReadRules rules) {
    Set<AtColumn> out = new LinkedHashSet<>();
    for (String path : paths) {
      AtColumn column = table.columns().get(path);
      column = column == null ? table.columnAround(path) : column;
      for (AtColumn one : column == null ? table.below(path) : List.of(column)) {
        if (!one.writeOnly() && table.visible(one.path(), rules) && table.visible(path, rules)) {
          out.add(one);
        }
      }
    }
    return List.copyOf(out);
  }

  // ── What clients are told ─────────────────────────────────────────────────

  /** The {@code actions} of {@code /meta}, for a table served at {@code httpPath}. */
  public List<Map<String, Object>> meta(String httpPath, ReadRules reads, ActionRules rules) {
    return Stream.concat(
            actions.values().stream()
                .filter(action -> rules.allows(action.name))
                .map(action -> action.meta(httpPath)),
            visible(reads).stream().flatMap(others -> others.meta(httpPath).stream()))
        .toList();
  }

  /** (a request that does not see which rows a view shows cannot do anything to them) */
  private List<OfferedActions> visible(ReadRules reads) {
    return offered.stream().filter(others -> others.visible(reads)).toList();
  }

  /**
   * {@code GET /meta/form/<name>}: the type of a form.
   *
   * @param paths as for {@link TableMeta#of(AtTable, String, ReadRules, Set, List, UnaryOperator)}
   */
  @SuppressWarnings("unchecked")
  public Map<String, Object> form(String name, ActionRules rules, UnaryOperator<String> paths) {
    AtNode type = forms.get(name);
    if (type == null
        || actions.values().stream()
            .noneMatch(
                action ->
                    action.form != null
                        && action.form.name().equals(name)
                        && rules.allows(action.name))) {
      throw RequestException.notFound();
    }
    return (Map<String, Object>) TableMeta.located(
        type.layout() != null ? type.layout().get("served") : AtJson.parse(type.served()), paths);
  }

  /** The model of a form, or null. */
  public AtNode formType(String name) {
    return forms.get(name);
  }

  /** What tells the actions of rows in a list; null when there are none to tell. */
  RowActions listed(ReadRules reads, ActionRules rules) {
    return listed(ofRows, visible(reads), reads, rules);
  }

  /** {@link #listed(ReadRules, ActionRules)}, for some of the table's own actions. */
  RowActions listed(List<TableAction> some, ReadRules reads, ActionRules rules) {
    return listed(some, List.of(), reads, rules);
  }

  private RowActions listed(
      List<TableAction> some, List<OfferedActions> others, ReadRules reads, ActionRules rules) {
    List<TableAction> allowed = some.stream().filter(action -> rules.allows(action.name)).toList();
    return allowed.isEmpty() && others.isEmpty()
        ? null
        : new RowActions(source, ids, allowed, others, reads, rules);
  }

  /** The columns a list with actions has whatever is asked for: a client needs them to run one. */
  List<AtColumn> kept(ReadRules reads) {
    return visible(reads).stream()
        .flatMap(others -> table.columns(others.paths()).stream())
        .toList();
  }

  /** {@code GET /meta/actions/<id>}: what the row can have now. {@code id} is decoded. */
  public Map<String, Object> available(String id, ReadRules reads, ActionRules rules) {
    return availableTo(id, reads, rules);
  }

  /** {@code GET /meta/actions?a=1&b=2}, by the fields of a primary key or unique index. */
  public Map<String, Object> availableByKey(String query, ReadRules reads, ActionRules rules) {
    return availableTo(RowKeys.formFields(OneQuery.split(query).fields()), reads, rules);
  }

  /** {@code sent} is a text, or texts by the names of fields. */
  private Map<String, Object> availableTo(Object sent, ReadRules reads, ActionRules rules) {
    Object id = sent;
    List<Map<String, Object>> found = List.of();
    RequestException noKey = null;
    try {
      found = keys.filters(sent, reads);
    } catch (RequestException e) {
      noKey = e;
    }
    if (noKey == null) {
      id = keys.now(sent, RowIdUse.Purpose.AVAILABLE, reads);
      found = id == sent ? found : keys.filters(id, reads);
    }
    Map<String, String> texts = texts(sent, id);
    List<RowActions.Listed> others =
        visible(reads).stream()
            .map(one -> one.available(texts))
            .filter(Objects::nonNull)
            .toList();
    // (what is no key of the view may be one of a table whose rows it shows)
    if (noKey != null && others.isEmpty()) {
      throw noKey;
    }
    RowActions.Listed all = RowActions.Listed.none();
    RowActions listed = listed(ofRows, reads, rules);
    if (listed != null) {
      List<String> fields =
          id instanceof Map && !found.isEmpty() ? List.copyOf(found.get(0).keySet()) : List.of();
      all.add(available(found, fields, reads, listed));
    }
    others.forEach(all::add);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("actions", all.names());
    if (!all.reasons().isEmpty()) {
      out.put("disabledReasons", all.reasons());
    }
    return out;
  }

  /** The fields of the row a client named, by the id it sent and the one the row has now. */
  private Map<String, String> texts(Object sent, Object id) {
    Map<String, String> out = new LinkedHashMap<>();
    if (sent instanceof Map<?, ?> fields) {
      fields.forEach((field, text) -> out.put((String) field, (String) text));
    }
    if (id != sent) {
      // (another key beside the one that counts may be an old one)
      table.rowIds().forEach(key -> key.fields().forEach(out::remove));
    }
    if (id instanceof Map<?, ?> fields) {
      fields.forEach((field, text) -> out.put((String) field, (String) text));
    } else if (table.preferredId().size() == 1) {
      out.put(table.preferredId().get(0), (String) id);
    }
    return out;
  }

  /** What the first row can have that meets one of the filters, which are about {@code fields}. */
  RowActions.Listed available(
      List<Map<String, Object>> filters, List<String> fields, ReadRules reads, RowActions listed) {
    Set<AtColumn> read = new LinkedHashSet<>(columns(table, table.preferredId(), ReadRules.ALL));
    read.addAll(columns(table, fields, ReadRules.ALL));
    read.addAll(listed.columns());
    Map<String, Object> row = null;
    for (Map<String, Object> filter : filters) {
      source.gate.values(filter);
      row = row == null ? first(source.where(filter, reads), List.copyOf(read)) : row;
    }
    return row == null ? RowActions.Listed.none() : listed.of(List.of(row)).get(0);
  }

  Map<String, Object> first(Condition where, List<AtColumn> columns) {
    List<Map<String, Object>> rows = source.find(columns, List.of(), where, List.of(), 1L, null).rows();
    return rows.isEmpty() ? null : rows.get(0);
  }

  // ── Runs ──────────────────────────────────────────────────────────────────

  /**
   * Prepares a run: checks what the client sent and whether the rows it names can have the action.
   * {@code body} is the parsed JSON, {@code {"ids": …, "input": …}}, or null for none.
   *
   * @throws RequestException when the client may not run it, or not on these rows
   * @throws IllegalArgumentException for an action that is not run here
   */
  public ActionRun start(String name, Object body, ReadRules reads, ActionRules rules) {
    return start(name, body, reads, rules, false);
  }

  /**
   * {@link #start(String, Object, ReadRules, ActionRules)}; with {@code skips}, rows that cannot have
   * the action are left out and told in the {@link ActionRun#summary}, whatever the action says.
   */
  public ActionRun start(
      String name, Object body, ReadRules reads, ActionRules rules, boolean skips) {
    TableAction action = actions.get(name);
    if (action == null || action.path == null) {
      throw new IllegalArgumentException("Action \"" + name + "\" is not run here");
    }
    if (!rules.allows(name)) {
      throw RequestException.forbiddenAction(name);
    }
    return new ActionRun(this, action, body, reads, rules, skips).prepare();
  }

  /**
   * {@code POST <view>/delegated-actions/<name>}: runs an action of another table on the rows of that
   * one which the view shows for a query, some at a time. {@code body} is the parsed JSON, {@code
   * {"query": …, "input": …}}.
   *
   * @return what came of the rows; null when nothing was run and the first batch failed: then the
   *     answer to that one is the answer
   * @throws RequestException when the client may not run it, or not like this
   */
  public Map<String, Object> runOffered(
      String name, Object body, ReadRules reads, ActionSource.Runner runner) {
    for (OfferedActions others : visible(reads)) {
      if (others.get(name) != null) {
        return others.run(others.get(name), body, reads, runner);
      }
    }
    throw RequestException.notFound();
  }
}
