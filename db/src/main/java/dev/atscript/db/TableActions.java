package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * The actions of a table: lists them for clients and prepares their runs. Made with the {@link
 * TableReader} of the table.
 */
public final class TableActions {
  /** Checks the query that names the rows of an action, and gives its filter. */
  interface Query {
    Map<String, Object> filter(String action, String query, ReadRules rules);
  }

  final AtTable table;
  final RowSource source;
  final RowKeys keys;
  final RowIds ids;
  final Query query;
  private final Map<String, TableAction> actions = new LinkedHashMap<>();
  private final List<TableAction> ofRows;
  private final Map<String, AtNode> forms = new HashMap<>();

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
  public List<Map<String, Object>> meta(String httpPath, ActionRules rules) {
    return actions.values().stream()
        .filter(action -> rules.allows(action.name))
        .map(action -> action.meta(httpPath))
        .toList();
  }

  /**
   * {@code GET /meta/form/<name>}: the type of a form.
   *
   * @param paths as for {@link TableMeta#of(AtTable, String, ReadRules, Set, List, UnaryOperator)}
   */
  public Object form(String name, ActionRules rules, UnaryOperator<String> paths) {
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
    return TableMeta.located(
        type.layout() != null ? type.layout().get("served") : AtJson.parse(type.served()), paths);
  }

  /** What tells the actions of rows in a list; null when there are none to tell. */
  RowActions listed(ReadRules reads, ActionRules rules) {
    List<TableAction> allowed =
        ofRows.stream().filter(action -> rules.allows(action.name)).toList();
    return allowed.isEmpty() ? null : new RowActions(source, ids, allowed, reads, rules);
  }

  /** {@code GET /meta/actions/<id>}: what the row can have now. {@code id} is decoded. */
  public Map<String, Object> available(String id, ReadRules reads, ActionRules rules) {
    return available(keys.scalar(id, reads), List.of(), reads, rules);
  }

  /** {@code GET /meta/actions?a=1&b=2}, by the fields of a primary key or unique index. */
  public Map<String, Object> availableByKey(String query, ReadRules reads, ActionRules rules) {
    List<Map<String, Object>> found =
        keys.compound(RowKeys.formFields(OneQuery.split(query).fields()), reads);
    List<String> fields = found.isEmpty() ? List.of() : List.copyOf(found.get(0).keySet());
    return available(found, fields, reads, rules);
  }

  private Map<String, Object> available(
      List<Map<String, Object>> filters, List<String> fields, ReadRules reads, ActionRules rules) {
    RowActions listed = listed(reads, rules);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("actions", List.of());
    if (listed == null) {
      return out;
    }
    Set<AtColumn> read = new LinkedHashSet<>(columns(table, table.preferredId(), ReadRules.ALL));
    read.addAll(columns(table, fields, ReadRules.ALL));
    read.addAll(listed.columns());
    Map<String, Object> row = null;
    for (Map<String, Object> filter : filters) {
      source.gate.values(filter);
      row = row == null ? first(source.where(filter, reads), List.copyOf(read)) : row;
    }
    if (row != null) {
      RowActions.Listed found = listed.of(List.of(row)).get(0);
      out.put("actions", found.names());
      if (!found.reasons().isEmpty()) {
        out.put("disabledReasons", found.reasons());
      }
    }
    return out;
  }

  Map<String, Object> first(Sql where, List<AtColumn> columns) {
    List<Map<String, Object>> rows = source.find(columns, List.of(), where, "", 1L, null).rows();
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
    TableAction action = actions.get(name);
    if (action == null || action.path == null) {
      throw new IllegalArgumentException("Action \"" + name + "\" is not run here");
    }
    if (!rules.allows(name)) {
      throw RequestException.forbiddenAction(name);
    }
    return new ActionRun(this, action, body, reads, rules.scope(name)).prepare();
  }
}
