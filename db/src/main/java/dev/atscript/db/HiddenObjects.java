package dev.atscript.db;

import dev.atscript.db.RelationReader.Load;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Leaves out what tells of a hidden value where rows are documents: an object that may be missing, of
 * which a request sees nothing though it has a field the request may not see. It is {@code {}} when
 * that field has a value, and null or not there when it has none.
 */
final class HiddenObjects {
  /** By field: the objects around it a row may be without, the outer ones first. */
  private final Map<String, List<String>> around = new LinkedHashMap<>();

  /** Those of the fields that nobody reads. */
  private final Set<String> sealed = new HashSet<>();

  HiddenObjects(AtTable table) {
    for (AtColumn column : table.columns().values()) {
      if (!column.derived()) {
        add(table, column.path());
        if (column.writeOnly() || column.sealed()) {
          sealed.add(column.path());
        }
      }
    }
    for (String path : table.writeOnly()) {
      add(table, path);
      sealed.add(path);
    }
  }

  private void add(AtTable table, String path) {
    List<String> objects = new ArrayList<>();
    for (int dot = path.indexOf('.'); dot >= 0; dot = path.indexOf('.', dot + 1)) {
      String object = path.substring(0, dot);
      if (!objects.isEmpty() || optional(table, object)) {
        objects.add(object);
      }
    }
    if (!objects.isEmpty()) {
      around.put(path, objects);
    }
  }

  private static boolean optional(AtTable table, String path) {
    AtTable.Empty empty = table.objects().get(path);
    AtColumn column = table.columns().get(path);
    return empty == null ? column != null && column.optional() : empty != AtTable.Empty.REQUIRED;
  }

  /** The objects to look at for a request. */
  private Set<String> of(ReadRules rules) {
    Set<String> out = new HashSet<>();
    around.forEach(
        (path, objects) -> {
          if (!out.contains(objects.get(objects.size() - 1))
              && (sealed.contains(path) || rules != ReadRules.ALL && !rules.visible(path))) {
            out.addAll(objects);
          }
        });
    return out;
  }

  /** Takes them out of rows for a client, and out of the related rows in them. */
  static void leaveOut(
      List<Map<String, Object>> rows, AtTable table, ReadRules rules, List<Load> with) {
    if (rows.isEmpty() || !table.dialect().documents()) {
      return;
    }
    table.hiddenObjects().leaveOut(rows, rules);
    for (Load load : with) {
      List<Map<String, Object>> related = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        Object value = row.get(load.relation().name());
        for (Object one : value instanceof List<?> list ? list : value == null ? List.of() : List.of(value)) {
          related.add(Values.object(one));
        }
      }
      leaveOut(related, load.source().table, load.rules(), load.with());
    }
  }

  void leaveOut(List<Map<String, Object>> rows, ReadRules rules) {
    Set<String> objects = of(rules);
    if (!objects.isEmpty()) {
      rows.forEach(row -> clear(row, "", objects));
    }
  }

  private static void clear(Map<?, ?> row, String prefix, Set<String> objects) {
    row.entrySet()
        .removeIf(
            field -> {
              String path = prefix + field.getKey();
              if (field.getValue() instanceof Map<?, ?> object) {
                clear(object, path + ".", objects);
                return object.isEmpty() && objects.contains(path);
              }
              if (field.getValue() instanceof List<?> list) {
                for (Object one : list) {
                  if (one instanceof Map<?, ?> object) {
                    clear(object, path + ".", objects);
                  }
                }
              }
              return field.getValue() == null && objects.contains(path);
            });
  }
}
