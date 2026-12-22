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
        table.columns().values().stream().filter(c -> !c.writeOnly() && !c.sealed()).toList();
    for (AtColumn column : readable) {
      Object ref = column.type().meta("db.amount.currency.ref");
      ref = ref == null ? column.type().meta("db.unit.ref") : ref;
      if (ref instanceof String path) {
        companions.put(column.path(), path);
      }
    }
  }

  /**
   * The columns for a checked {@code $select}: paths, {@code {path: 1}} or {@code {path: 0}} flags,
   * or null for all. The fields rows are addressed by always come along. A selection of nothing
   * readable never reads more than was asked: it gives those fields. Where there are none, a list is
   * refused and exclusions give no column, which is refused by reading rows, not by counting them.
   */
  Selected columns(Object select, ReadRules rules) {
    List<AtColumn> open = open(rules);
    Set<AtColumn> out = new LinkedHashSet<>();
    boolean names = false;
    if (select == null) {
      out.addAll(open);
    } else if (select instanceof Map<?, ?> flags && flags.containsValue(0L)) {
      open.stream().filter(column -> !excluded(column.path(), flags)).forEach(out::add);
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
    }
    add(out, table.preferredId(), open);
    Selected selected = table.host().selected(List.copyOf(out), select, rules);
    if (out.isEmpty() && names && selected.host().isEmpty()) {
      throw RequestException.invalidQuery("$select", "it names no readable field");
    }
    return selected;
  }

  /**
   * The columns for a checked {@code $select} on related rows. What they are joined by comes along,
   * and a selection of nothing readable gives the primary key.
   */
  List<AtColumn> related(Object select, List<String> joined, ReadRules rules) {
    List<AtColumn> open = open(rules);
    if (select == null) {
      return open;
    }
    Set<AtColumn> out = new LinkedHashSet<>();
    if (select instanceof Map<?, ?> flags && flags.containsValue(0L)) {
      open.stream().filter(column -> !excluded(column.path(), flags)).forEach(out::add);
    } else {
      List<String> paths = new ArrayList<>();
      Iterable<?> named = select instanceof Map<?, ?> flags ? flags.keySet() : (List<?>) select;
      named.forEach(path -> paths.add((String) path));
      add(out, paths, open);
      if (out.isEmpty()) {
        add(out, table.primaryKey(), open);
      }
    }
    if (out.isEmpty()) {
      throw RequestException.invalidQuery("$select", "it names no readable field");
    }
    add(out, joined, open);
    return List.copyOf(out);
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
  private static boolean excluded(String path, Map<?, ?> flags) {
    if (flags.containsKey(path)) {
      return true;
    }
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (flags.containsKey(path.substring(0, dot))) {
        return true;
      }
    }
    return false;
  }

  private void add(Set<AtColumn> out, List<String> paths, List<AtColumn> open) {
    for (String path : paths) {
      AtColumn column = table.columns().get(path);
      if (column != null) {
        if (open.contains(column)) {
          out.add(column);
        }
      } else {
        table.below(path).stream().filter(open::contains).forEach(out::add);
      }
    }
  }
}
