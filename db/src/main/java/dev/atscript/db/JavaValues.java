package dev.atscript.db;

import dev.atscript.AtDef;
import dev.atscript.AtEnum;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.query.Filters;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Rows and filters an application writes with the values its records have, as the JSON values clients
 * send: a {@link BigDecimal} or a {@code long} as text where the field is exact, a constant of an enum
 * as its value, a record as an object. What fits no field stays as it is, to be refused where it is
 * checked. A map without such values is given back itself.
 */
final class JavaValues {
  private JavaValues() {}

  /** A new row, or a patch with its operators. */
  static Map<String, Object> row(AtTable table, Map<String, Object> row) {
    return plain(row) ? row : fields(List.of(table.type()), row, table, false);
  }

  /**
   * A row of a client, before the application adds values of its own to it. A client sends an exact
   * number as text: another number there becomes a {@code Double}, which stays one, and is refused.
   */
  static Map<String, Object> sent(AtTable table, Map<String, Object> row) {
    return plain(row) ? row : fields(List.of(table.type()), row, table, true);
  }

  static Map<String, Object> filter(AtTable table, Map<String, Object> filter) {
    return plain(filter) ? filter : conditions(filter, table, path -> typeOf(table, path));
  }

  /** A filter for rows that are in no table. */
  static Map<String, Object> filter(AtNode type, Map<String, Object> filter) {
    return plain(filter) ? filter : conditions(filter, null, path -> at(type, path));
  }

  /** Whether there are JSON values only. (A number may still have to become text.) */
  private static boolean plain(Object value) {
    if (value instanceof Map<?, ?> map) {
      for (Object item : map.values()) {
        if (!plain(item)) {
          return false;
        }
      }
      return true;
    }
    if (value instanceof List<?> list) {
      for (Object item : list) {
        if (!plain(item)) {
          return false;
        }
      }
      return true;
    }
    return value == null || value instanceof String || value instanceof Boolean
        || value instanceof Double;
  }

  // ── Filters ───────────────────────────────────────────────────────────────

  private static Map<String, Object> conditions(
      Map<?, ?> filter, AtTable table, Function<String, AtNode> types) {
    Map<String, Object> out = new LinkedHashMap<>();
    filter.forEach(
        (name, value) -> {
          String key = (String) name;
          Object given = value;
          if (Filters.isLogicalKey(key)) {
            if (value instanceof Map<?, ?> one) {
              given = conditions(one, table, types);
            } else if (value instanceof List<?> all) {
              given = each(all, one -> one instanceof Map<?, ?> m ? conditions(m, table, types) : one);
            }
          } else if (Filters.hasRelationOp(value)) {
            given = related((Map<?, ?>) value, table, key);
          } else {
            given = operand(types.apply(key), value);
          }
          out.put(key, given);
        });
    return out;
  }

  private static Object related(Map<?, ?> ops, AtTable table, String path) {
    AtTable.Relation relation = table == null ? null : table.relation(path);
    if (relation == null || !relation.name().equals(path)) {
      return ops;
    }
    AtTable target = table.related(relation);
    Map<String, Object> out = new LinkedHashMap<>();
    ops.forEach(
        (op, inside) ->
            out.put(
                (String) op,
                inside instanceof Map<?, ?> m
                    ? conditions(m, target, field -> typeOf(target, field))
                    : inside));
    return out;
  }

  /** What a field is compared with: a value, a list of them, or operators with either. */
  private static Object operand(AtNode type, Object value) {
    if (value instanceof Map<?, ?> ops) {
      Map<String, Object> out = new LinkedHashMap<>();
      ops.forEach((op, item) -> out.put((String) op, operand(type, item)));
      return out;
    }
    return value instanceof List<?> list
        ? each(list, item -> operand(type, item))
        : leaf(type == null ? List.of() : List.of(type), value, false);
  }

  private static AtNode typeOf(AtTable table, String path) {
    AtColumn column = table.columns().get(path);
    return column == null ? null : column.type();
  }

  private static AtNode at(AtNode type, String path) {
    AtNode out = type;
    for (String name : path.split("\\.")) {
      List<AtNode> found = out == null ? List.of() : inside(List.of(out), name);
      out = found.size() == 1 ? found.get(0) : null;
    }
    return out;
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  private static Map<String, Object> fields(
      List<AtNode> types, Map<?, ?> row, AtTable table, boolean sent) {
    Map<String, Object> out = new LinkedHashMap<>();
    row.forEach(
        (name, value) -> {
          String key = (String) name;
          List<AtNode> of = inside(types, key);
          if (of.isEmpty() && table != null && table.columns().containsKey(key)) {
            of = List.of(table.columns().get(key).type());
          }
          out.put(key, value(of, value, sent));
        });
    return out;
  }

  /** {@code types}: those the value may be of. */
  private static Object value(List<AtNode> types, Object value, boolean sent) {
    if (value instanceof Map<?, ?> map) {
      return map.containsKey("$inc") || map.containsKey("$dec") || map.containsKey("$mul")
          ? map
          : fields(types, map, null, sent);
    }
    if (value instanceof List<?> list) {
      List<AtNode> items = new ArrayList<>();
      members(
          types,
          type -> {
            if (type.type().of() != null) {
              items.add(type.type().of());
            }
          });
      return each(list, item -> value(items, item, sent));
    }
    return leaf(types, value, sent);
  }

  /** The types of a property. An operator of a patch has values of the field it is for. */
  private static List<AtNode> inside(List<AtNode> types, String name) {
    if (name.startsWith("$")) {
      return types;
    }
    List<AtNode> out = new ArrayList<>();
    members(
        types,
        type -> {
          AtNode prop = type.prop(name);
          if (prop != null) {
            out.add(prop);
            return;
          }
          for (AtDef.PropPattern pattern : type.type().propPatterns()) {
            if (pattern.matches(name)) {
              out.add(pattern.node());
            }
          }
        });
    return out;
  }

  // ── One value ─────────────────────────────────────────────────────────────

  private static Object leaf(List<AtNode> types, Object value, boolean sent) {
    if (value instanceof AtEnum constant) {
      return constant.value();
    }
    if (value instanceof AtModel model) {
      return model.toMap();
    }
    boolean whole = value instanceof Long || value instanceof Integer || value instanceof BigInteger;
    if (!whole && !(value instanceof BigDecimal)) {
      return value;
    }
    boolean[] is = new boolean[3];
    members(
        types,
        type -> {
          String design = type.type().designType();
          is[0] |= "decimal".equals(design);
          is[1] |= "long".equals(design);
          is[2] |= "number".equals(design);
        });
    if (is[2] || !is[0] && !(is[1] && whole)) {
      return value;
    }
    if (sent) {
      return ((Number) value).doubleValue();
    }
    return value instanceof BigDecimal exact ? exact.toPlainString() : value.toString();
  }

  /** Each of the types, and of those a union or an intersection has. */
  private static void members(List<AtNode> types, Consumer<AtNode> visit) {
    for (AtNode type : types) {
      switch (type.type().kind()) {
        case UNION, INTERSECTION -> members(type.type().items(), visit);
        default -> visit.accept(type);
      }
    }
  }

  private static List<Object> each(List<?> list, Function<Object, Object> change) {
    List<Object> out = new ArrayList<>(list.size());
    list.forEach(item -> out.add(change.apply(item)));
    return out;
  }
}
