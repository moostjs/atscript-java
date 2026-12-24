package dev.atscript.db;

import dev.atscript.db.RowSource.Found;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/** The fields of a view the application computes after a read, by {@code @db.compute.host}. */
final class HostFields {
  /**
   * What a request reads.
   *
   * @param columns what clients get of the database
   * @param host the fields to compute
   * @param inputs the columns those need
   */
  record Selected(List<AtColumn> columns, Set<String> host, List<AtColumn> inputs) {
    /** This, and some columns clients get whatever they asked for. */
    Selected with(List<AtColumn> more) {
      Set<AtColumn> all = new LinkedHashSet<>(columns);
      return all.addAll(more) ? new Selected(List.copyOf(all), host, inputs) : this;
    }
  }

  private final AtTable table;

  /** The fields, each with the paths it is computed from. */
  private final Map<String, List<String>> inputs = new LinkedHashMap<>();

  /** As {@link #inputs}, with all there is inside of an object. */
  private final Map<String, List<String>> sources = new LinkedHashMap<>();

  HostFields(AtTable table, Map<String, Object> fields) {
    this.table = table;
    fields.forEach(
        (name, raw) -> {
          List<String> paths = ((List<?>) raw).stream().map(String.class::cast).toList();
          inputs.put(name, paths);
          sources.put(
              name,
              paths.stream()
                  .flatMap(path -> Stream.concat(Stream.of(path), table.pathsBelow(path)))
                  .toList());
        });
  }

  Set<String> names() {
    return inputs.keySet();
  }

  boolean has(String path) {
    return inputs.containsKey(path);
  }

  List<String> sources(String path) {
    return sources.getOrDefault(path, List.of());
  }

  /** Adds what a checked {@code $select} asks to compute to the columns it reads. */
  Selected selected(List<AtColumn> columns, Object select, ReadRules rules) {
    Set<String> asked = new LinkedHashSet<>();
    for (String name : inputs.keySet()) {
      if (asked(name, select) && table.visible(name, rules)) {
        asked.add(name);
      }
    }
    if (select instanceof Map<?, ?> flags && flags.containsValue(0L)) {
      dropNarrowed(asked, flags.keySet());
    }
    Set<AtColumn> read = new LinkedHashSet<>();
    for (String name : asked) {
      for (String path : inputs.get(name)) {
        read.addAll(table.reading(path));
      }
    }
    if (columns.isEmpty() && read.isEmpty()) {
      if (!asked.isEmpty()) {
        // (something has to be read of a row)
        table.columns().values().stream()
            .filter(column -> !column.writeOnly() && table.visible(column.path(), rules))
            .limit(1)
            .forEach(read::add);
      }
      // (exclusions that leave nothing are refused by reading rows, not by counting them)
      boolean names =
          rules.namesFields()
              || select != null
                  && !(select instanceof Map<?, ?> flags && flags.containsValue(0L));
      if (read.isEmpty()
          && names
          && inputs.keySet().stream().anyMatch(name -> asked(name, select) && rules.given(name))) {
        throw RequestException.invalidQuery("$select", "it excludes every field");
      }
    }
    return new Selected(columns, asked, List.copyOf(read));
  }

  /**
   * Leaves out the fields computed from a value that is excluded twice, itself and a part of it: it
   * is read for them, but less that part.
   */
  private void dropNarrowed(Set<String> asked, Set<?> excluded) {
    Set<String> left = new LinkedHashSet<>();
    excluded.forEach(path -> left.add((String) path));
    for (String name : asked) {
      for (String input : inputs.get(name)) {
        String around = input;
        while (around != null && !left.contains(around)) {
          around = around(around);
        }
        if (around != null) {
          left.remove(around);
        } else {
          left.removeIf(path -> path.startsWith(input + "."));
        }
      }
    }
    asked.removeIf(
        name ->
            inputs.get(name).stream()
                .anyMatch(
                    input ->
                        left.stream()
                            .anyMatch(
                                path ->
                                    path.equals(input)
                                        || path.startsWith(input + ".")
                                        || input.startsWith(path + "."))));
  }

  private static String around(String path) {
    int dot = path.lastIndexOf('.');
    return dot < 0 ? null : path.substring(0, dot);
  }

  static boolean asked(String name, Object select) {
    if (select instanceof Map<?, ?> flags) {
      return flags.containsValue(0L) ? !flags.containsKey(name) : flags.containsKey(name);
    }
    return select == null || ((List<?>) select).contains(name);
  }

  /** Puts the computed fields into rows read with their inputs, and nothing else. */
  void fill(Found found, Selected selected, HostValues values) {
    if (selected.host.isEmpty() || found.rows().isEmpty()) {
      return;
    }
    Set<AtColumn> read = new LinkedHashSet<>(selected.columns);
    read.addAll(selected.inputs);
    List<Map<String, Object>> rows =
        found.of().apply(IntStream.range(0, read.size()).toArray());
    for (int i = 0; i < rows.size(); i++) {
      // (related rows, and what a search or an action adds)
      found.rows().get(i).forEach(rows.get(i)::putIfAbsent);
    }
    values.fill(new ArrayList<>(rows), selected.host);
    for (int i = 0; i < rows.size(); i++) {
      for (String name : selected.host) {
        if (rows.get(i).containsKey(name)) {
          found.rows().get(i).put(name, rows.get(i).get(name));
        }
      }
    }
    if (!table.dialect().documents()) {
      return;
    }
    // (an object is there as it is stored, and empty once what was read for them is gone)
    for (AtColumn input : selected.inputs) {
      if (!selected.columns.contains(input) && around(input.path()) != null) {
        found.rows().forEach(row -> dropEmpty(row, around(input.path())));
      }
    }
  }

  /** Takes out an object with nothing left of it, and so those around it. */
  private static void dropEmpty(Map<String, Object> row, String path) {
    Map<?, ?> at = row;
    String[] keys = path.split("\\.");
    for (int i = 0; i < keys.length - 1; i++) {
      if (!(at.get(keys[i]) instanceof Map<?, ?> next)) {
        return;
      }
      at = next;
    }
    String last = keys[keys.length - 1];
    if (at.get(last) instanceof Map<?, ?> object && object.isEmpty()) {
      at.remove(last);
      if (keys.length > 1) {
        dropEmpty(row, around(path));
      }
    }
  }
}
