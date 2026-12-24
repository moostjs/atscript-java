package dev.atscript.db;

import dev.atscript.db.HostFields.Selected;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The columns a {@code $select} reads. */
final class Selection {
  private final AtTable table;

  /** Every column that is ever read back. */
  private final List<AtColumn> readable;

  /** Fields that mean nothing without another: an amount and its currency. */
  private final Map<String, String> companions = new LinkedHashMap<>();

  Selection(AtTable table) {
    this.table = table;
    this.readable =
        table.columns().values().stream()
            .filter(c -> !c.writeOnly() && !c.sealed() && !insideOfSealed(c))
            .toList();
    for (AtColumn column : readable) {
      if (column.quantity() != null) {
        companions.put(column.path(), column.quantity());
      }
    }
  }

  private boolean insideOfSealed(AtColumn column) {
    AtColumn around = table.columnAround(column.path());
    return around != null && (around.sealed() || insideOfSealed(around));
  }

  /**
   * The columns for a checked {@code $select}: paths, {@code {path: 1}} or {@code {path: 0}} flags,
   * or null for all. The fields rows are addressed by always come along, and the version with fields
   * that are named. A selection of nothing readable never reads more than was asked: it gives those
   * fields. Where there are none, a list is refused and exclusions give no column, which is refused by
   * reading rows, not by counting them.
   */
  Selected columns(Object select, ReadRules rules) {
    List<AtColumn> open = open(rules);
    Set<AtColumn> out = new LinkedHashSet<>();
    boolean names = false;
    if (select == null) {
      open.stream().filter(this::told).forEach(out::add);
    } else if (select instanceof Map<?, ?> flags && flags.containsValue(0L)) {
      open.stream()
          .filter(column -> told(column) && !excluded(column.path(), flags))
          .forEach(out::add);
    } else {
      names = true;
      List<String> paths = new ArrayList<>();
      Iterable<?> named = select instanceof Map<?, ?> flags ? flags.keySet() : (List<?>) select;
      named.forEach(path -> paths.add((String) path));
      add(out, paths, open);
      for (String path : paths) {
        if (companions.containsKey(path)) {
          add(out, List.of(companions.get(path)), open);
        }
      }
      // (a row that is saved without it is not checked for conflicts)
      if (table.versionColumn() != null) {
        add(out, List.of(table.versionColumn()), open);
      }
    }
    add(out, table.preferredId(), open);
    if (table.dialect().documents() && !table.insertOnly()) {
      add(out, List.of("_id"), open);
    }
    Selected selected = table.host().selected(List.copyOf(out), select, rules);
    if (out.isEmpty() && names && selected.host().isEmpty()) {
      throw RequestException.invalidQuery("$select", "it names no readable field");
    }
    return selected;
  }

  /**
   * The columns for a checked {@code $select} on related rows. What they are joined by comes along
   * unless it is excluded, and a selection of nothing readable gives the primary key.
   */
  List<AtColumn> related(Object select, List<String> joined, ReadRules rules) {
    List<AtColumn> open = open(rules);
    List<AtColumn> given =
        open.stream().filter(column -> told(column) && rules.given(column.path())).toList();
    Set<AtColumn> out = new LinkedHashSet<>();
    if (select == null) {
      out.addAll(given);
      if (out.isEmpty()) {
        add(out, table.primaryKey(), open);
      }
      if (out.isEmpty()) {
        throw RequestException.invalidQuery("$select", "it names no readable field");
      }
      if (rules.namesFields()) {
        add(out, joined, open);
      }
      return List.copyOf(out);
    }
    if (select instanceof Map<?, ?> flags && flags.containsValue(0L)) {
      given.stream().filter(column -> !excluded(column.path(), flags)).forEach(out::add);
      if (out.isEmpty()) {
        throw RequestException.invalidQuery("$select", "it excludes every field");
      }
      return List.copyOf(out);
    }
    List<String> paths = new ArrayList<>();
    Iterable<?> named = select instanceof Map<?, ?> flags ? flags.keySet() : (List<?>) select;
    named.forEach(path -> paths.add((String) path));
    add(out, paths, open);
    if (out.isEmpty()) {
      add(out, table.primaryKey(), open);
    }
    if (out.isEmpty()) {
      throw RequestException.invalidQuery("$select", "it names no readable field");
    }
    add(out, joined, open);
    return List.copyOf(out);
  }

  /** Whether a column is read unless told otherwise: nothing names a row of a time series. */
  private boolean told(AtColumn column) {
    return !(table.insertOnly() && table.dialect().documents() && column.path().equals("_id"));
  }

  private List<AtColumn> open(ReadRules rules) {
    return rules == ReadRules.ALL
        ? readable
        : readable.stream().filter(c -> table.visible(c.path(), rules)).toList();
  }

  /** Refuses a {@code $select} that both names fields and excludes some. */
  static void checkMixed(Object select) {
    if (select instanceof Map<?, ?> flags
        && flags.containsValue(0L)
        && flags.containsValue(1L)) {
      throw RequestException.invalidQuery(
          "$select", "Mixed inclusion/exclusion $select maps are not supported");
    }
  }

  /** Whether a path, or an object around it, is excluded. */
  private boolean excluded(String path, Map<?, ?> flags) {
    if (flags.containsKey(path)) {
      return true;
    }
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (flags.containsKey(path.substring(0, dot))) {
        return true;
      }
    }
    // (of a value less a part of it, only the other parts are left)
    return table.dialect().documents()
        && flags.keySet().stream().anyMatch(flag -> ((String) flag).startsWith(path + "."));
  }

  private void add(Set<AtColumn> out, List<String> paths, List<AtColumn> open) {
    for (String path : paths) {
      // (a part of a value that is never read whole may be asked for)
      AtColumn column = table.columns().get(path);
      boolean part = column != null && insideOfSealed(column) && !column.writeOnly();
      table.reading(path).stream()
          .filter(one -> open.contains(one) || part && one == column)
          .forEach(out::add);
    }
  }
}
