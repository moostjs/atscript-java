package dev.atscript.db;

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
   * The columns for a checked {@code $select}: paths, {@code {path: 0}} exclusions, or null for all.
   * The fields rows are addressed by are always read. What may not be read is left out silently; a
   * selection of nothing else reads everything.
   */
  List<AtColumn> columns(Object select, ReadRules rules) {
    List<AtColumn> open =
        rules == ReadRules.ALL
            ? readable
            : readable.stream().filter(c -> table.visible(c.path(), rules)).toList();
    if (select == null) {
      return open;
    }
    Set<AtColumn> out = new LinkedHashSet<>();
    if (select instanceof Map<?, ?> flags) {
      Set<String> excluded = excluded(flags);
      if (excluded.isEmpty() && flags.containsValue(1L)) {
        // (fields beside exclusions of what is never read)
        return columns(
            flags.keySet().stream().filter(path -> flags.get(path).equals(1L)).toList(), rules);
      }
      open.stream().filter(column -> !touches(column.path(), excluded)).forEach(out::add);
      add(out, table.preferredId(), open);
    } else {
      List<String> paths = new ArrayList<>();
      ((List<?>) select).forEach(path -> paths.add((String) path));
      add(out, paths, open);
      if (out.isEmpty() && !paths.isEmpty()) {
        return open;
      }
      for (String path : paths) {
        if (companions.containsKey(path)) {
          add(out, List.of(companions.get(path)), open);
        }
      }
      add(out, table.preferredId(), open);
    }
    return out.isEmpty() ? open : List.copyOf(out);
  }

  private Set<String> excluded(Map<?, ?> flags) {
    Set<String> out = new LinkedHashSet<>();
    int included = 0;
    for (Map.Entry<?, ?> entry : flags.entrySet()) {
      AtColumn column = table.columns().get((String) entry.getKey());
      if (column != null && !readable.contains(column)) {
        continue;
      }
      if (((Number) entry.getValue()).intValue() == 0) {
        out.add((String) entry.getKey());
      } else {
        included++;
      }
    }
    if (included > 0 && !out.isEmpty()) {
      throw RequestException.invalidQuery(
          "$select", "Mixed inclusion/exclusion $select maps are not supported");
    }
    return out;
  }

  /** Whether a path, or an object around it, is excluded. */
  private static boolean touches(String path, Set<String> excluded) {
    if (excluded.contains(path)) {
      return true;
    }
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (excluded.contains(path.substring(0, dot))) {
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
