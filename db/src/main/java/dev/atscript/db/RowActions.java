package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Tells which of some actions each row can have, for one request. */
final class RowActions {
  /** The names, and why others are refused: by name, only those with a reason. */
  record Listed(List<String> names, Map<String, String> reasons) {
    static Listed none() {
      return new Listed(new ArrayList<>(), new LinkedHashMap<>());
    }

    void add(Listed more) {
      names.addAll(more.names);
      reasons.putAll(more.reasons);
    }
  }

  private final RowIds ids;
  private final AtTable table;
  private final List<TableAction> actions;
  private final List<AtColumn> columns;

  /** The condition of each action that has one; the same object for equal ones. */
  private final Map<TableAction, Map<String, Object>> scopes = new LinkedHashMap<>();

  private final Map<Map<String, Object>, Condition> conditions = new LinkedHashMap<>();
  private final Condition within;

  /** What each action may not see of what is read for others: what it says of a row must not tell. */
  private final Map<TableAction, List<AtColumn>> hidden = new HashMap<>();

  /** What other tables add, for the rows of theirs that these show. */
  private final List<OfferedActions> offered;

  RowActions(
      RowSource source,
      RowIds ids,
      List<TableAction> actions,
      List<OfferedActions> offered,
      ReadRules reads,
      ActionRules rules) {
    this.ids = ids;
    this.table = source.table;
    this.actions = actions;
    this.offered = offered;
    Map<Map<String, Object>, Map<String, Object>> known = new LinkedHashMap<>();
    for (TableAction action : actions) {
      Map<String, Object> scope = rules.scope(action.name);
      if (scope != null && !scope.isEmpty()) {
        scopes.put(action, known.computeIfAbsent(scope, key -> key));
      }
    }
    this.within = scopes.isEmpty() ? Condition.ALL : source.within(reads.scope());
    known.keySet().forEach(scope -> conditions.put(scope, source.within(scope)));
    Set<AtColumn> needed = new LinkedHashSet<>();
    if (!scopes.isEmpty() || actions.stream().anyMatch(action -> action.refuse != null)) {
      needed.addAll(table.columns(table.preferredId()));
    }
    for (TableAction action : actions) {
      if (action.refuse != null) {
        needed.addAll(TableActions.columns(table, action, reads, rules));
      }
    }
    this.columns = List.copyOf(needed);
    for (TableAction action : actions) {
      if (action.refuse != null) {
        Set<AtColumn> own = new HashSet<>(TableActions.columns(table, action, reads, rules));
        own.addAll(table.columns(table.preferredId()));
        List<AtColumn> others = columns.stream().filter(one -> !own.contains(one)).toList();
        if (!others.isEmpty()) {
          hidden.put(action, others);
        }
      }
    }
  }

  /** The row as an action sees it. */
  private Map<String, Object> seen(TableAction action, Map<String, Object> row) {
    Map<String, Object> out = row;
    for (AtColumn column : hidden.getOrDefault(action, List.of())) {
      out = without(out, column.path());
    }
    return out;
  }

  private static Map<String, Object> without(Map<String, Object> row, String path) {
    int dot = path.indexOf('.');
    String name = dot < 0 ? path : path.substring(0, dot);
    if (!row.containsKey(name)) {
      return row;
    }
    Map<String, Object> out = new LinkedHashMap<>(row);
    if (dot < 0) {
      out.remove(name);
    } else if (row.get(name) instanceof Map<?, ?> inside) {
      Map<String, Object> rest = without(Values.object(inside), path.substring(dot + 1));
      if (rest.isEmpty()) {
        out.remove(name);
      } else {
        out.put(name, rest);
      }
    }
    return out;
  }

  /** What is read of the rows to decide. */
  List<AtColumn> columns() {
    return columns;
  }

  /** Adds {@code $actions} and {@code $disabledReasons} to the rows. */
  void addTo(RowSource.Found found) {
    List<Listed> listed = of(found.of().apply(found.at(columns)));
    offered.forEach(others -> others.addTo(found.rows(), listed));
    for (int i = 0; i < listed.size(); i++) {
      Map<String, Object> row = found.rows().get(i);
      row.put("$actions", listed.get(i).names);
      if (!listed.get(i).reasons.isEmpty()) {
        row.put("$disabledReasons", listed.get(i).reasons);
      }
    }
  }

  /** Which of the table's own actions each row can have; they hold the values of {@link #columns}. */
  List<Listed> of(List<Map<String, Object>> rows) {
    Map<Map<String, Object>, boolean[]> inside = new LinkedHashMap<>();
    conditions.forEach((scope, condition) -> inside.put(scope, inside(rows, condition)));
    List<Listed> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      Listed listed = Listed.none();
      for (TableAction action : actions) {
        Map<String, Object> scope = scopes.get(action);
        if (scope != null && !inside.get(scope)[i]) {
          continue;
        }
        String refusal =
            action.refuse == null
                ? null
                : action.refuse.apply(
                    new ActionRow(
                        null, seen(action, rows.get(i)), table.preferredId(), action.fields));
        if (refusal == null) {
          listed.names.add(action.name);
        } else if (!refusal.isEmpty()) {
          listed.reasons.put(action.name, refusal);
        }
      }
      out.add(listed);
    }
    return out;
  }

  /** Whether each row meets a condition. One without an id is not known to. */
  private boolean[] inside(List<Map<String, Object>> rows, Condition condition) {
    boolean[] out = new boolean[rows.size()];
    List<String> key = table.preferredId();
    List<Map<String, Object>> asked = new ArrayList<>();
    List<Integer> at = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> id = RowIds.key(rows.get(i), key);
      if (!key.isEmpty() && !id.containsValue(null)) {
        asked.add(id);
        at.add(i);
      }
    }
    if (!asked.isEmpty()) {
      List<Map<String, Object>> found = ids.find(asked, condition.and(within), List.of(), null);
      for (int i = 0; i < found.size(); i++) {
        out[at.get(i)] = found.get(i) != null;
      }
    }
    return out;
  }
}
