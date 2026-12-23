package dev.atscript.db;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a patch does to the columns of its row. */
final class RowPatch {
  /** New values, by field path. */
  final Map<String, Object> values = new LinkedHashMap<>();

  final Map<String, Values.FieldOp> ops = new LinkedHashMap<>();

  /** Array operators, by the path of the array. */
  final Map<String, Map<String, Object>> arrays = new LinkedHashMap<>();

  private final AtTable table;
  private final WriteLayout layout;
  private final Set<String> secrets;

  RowPatch(AtTable table, Map<String, Object> patch) {
    this.table = table;
    this.layout = table.writes();
    this.secrets = TypeShape.writeOnly(table.type());
    object(patch, "");
  }

  boolean isEmpty() {
    return values.isEmpty() && ops.isEmpty() && arrays.isEmpty();
  }

  private void object(Map<String, Object> patch, String prefix) {
    patch.forEach(
        (name, value) -> {
          String path = prefix + name;
          if (table.primaryKey().contains(path)) {
            return;
          }
          boolean object = table.objects().containsKey(path);
          if (!(value instanceof Map)) {
            if (value == null && object && !table.dialect().documents()) {
              // (all of them may be null when the object may)
              optional(path).forEach(leaf -> values.put(leaf, null));
            } else {
              values.put(path, value);
            }
            return;
          }
          Map<String, Object> given = Values.object(value);
          Values.FieldOp op = Values.fieldOp(value);
          if (layout.arrays.contains(path)) {
            if (given.containsKey("$replace")) {
              values.put(path, given.get("$replace"));
            } else {
              arrays.put(path, given);
            }
          } else if (object && table.wholeObject(path)) {
            values.put(path, value);
          } else if (layout.merge.contains(path)) {
            object(given, path + ".");
          } else if (object) {
            object(given, path + ".");
            // (the object is a new one: what it leaves out is gone, but for what it cannot know)
            if (table.dialect().documents()) {
              for (String field : table.optionalIn(path)) {
                if (!given.containsKey(field.substring(path.length() + 1))
                    && !secrets.contains(field)) {
                  values.put(field, null);
                }
              }
              return;
            }
            for (String leaf : optional(path)) {
              if (!written(leaf) && !kept(leaf, path, given)) {
                values.put(leaf, null);
              }
            }
          } else if (op != null) {
            ops.put(path, op);
          } else {
            values.put(path, value);
          }
        });
  }

  private List<String> optional(String path) {
    return table.below(path).stream().filter(AtColumn::optional).map(AtColumn::path).toList();
  }

  private boolean written(String leaf) {
    return values.containsKey(leaf) || ops.containsKey(leaf);
  }

  /** Whether a field missing from a new object is write-only, or in an object that is merged. */
  private boolean kept(String leaf, String around, Map<String, Object> given) {
    Object node = given;
    String path = around;
    for (String name : leaf.substring(around.length() + 1).split("\\.")) {
      Map<String, Object> object = Values.object(node);
      path += "." + name;
      if (!object.containsKey(name)) {
        return secrets.contains(path);
      }
      node = object.get(name);
      if (!(node instanceof Map)) {
        return false;
      }
      if (layout.merge.contains(path)) {
        return true;
      }
    }
    return false;
  }

  /** Whether the patch changes only fields that do not count as a new version. */
  static boolean exempt(AtTable table, Map<String, Object> patch) {
    return !table.writes().exempt.isEmpty() && Boolean.TRUE.equals(exempt(table, patch, ""));
  }

  /** True when all changes are exempt, false when one is not, null for no change. */
  private static Boolean exempt(AtTable table, Map<String, Object> patch, String prefix) {
    WriteLayout layout = table.writes();
    Boolean out = null;
    for (Map.Entry<String, Object> entry : patch.entrySet()) {
      String path = prefix + entry.getKey();
      if (table.primaryKey().contains(path)
          || layout.now.contains(path)
          || layout.count.contains(path)) {
        continue;
      }
      if (layout.exempt(path)) {
        out = true;
        continue;
      }
      if (!(entry.getValue() instanceof Map)
          || Values.fieldOp(entry.getValue()) != null
          || layout.arrays.contains(path)
          || !layout.merge.contains(path)) {
        return false;
      }
      Boolean inner = exempt(table, Values.object(entry.getValue()), path + ".");
      if (Boolean.FALSE.equals(inner)) {
        return false;
      }
      out = inner == null ? out : inner;
    }
    return out;
  }

  /** The columns whose stored value the patch builds on. */
  Set<AtColumn> read() {
    Set<AtColumn> out = new LinkedHashSet<>();
    arrays.keySet().forEach(path -> out.add(table.columns().get(path)));
    return out;
  }
}
