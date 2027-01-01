package dev.atscript;

import dev.atscript.Checks.Bound;
import dev.atscript.ValidatorOptions.Partial;
import dev.atscript.ValidatorOptions.UnknownProps;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The quick answer for valid values: passes only when {@link Walk} would, and makes no errors or
 * paths. Anything else is left to the walk, which tells what is wrong.
 */
final class FastCheck {
  /** Failed branches of nested unions after which the walk, which remembers them, takes over. */
  private static final int MAX_WASTE = 256;

  private final ValidatorOptions options;
  private List<Object> strips;
  private int unionDepth;
  private int waste;

  FastCheck(ValidatorOptions options) {
    this.options = options;
  }

  /** Whether nothing but the value and the type decides the outcome. */
  static boolean applies(ValidatorOptions o) {
    return o.plugins.isEmpty() && o.replace == null && o.partialIf == null && o.skip.isEmpty();
  }

  boolean passes(AtNode node, Object value) {
    if (!check(node, value, true)) {
      return false;
    }
    if (strips != null && !options.checkOnly) {
      Validator.strip(strips);
    }
    return true;
  }

  /** {@link #passes} without removing anything from the value. */
  boolean check(AtNode node, Object value) {
    return check(node, value, true);
  }

  private boolean check(AtNode node, Object value, boolean top) {
    if (node.optional && (value == null || value == Undefined.INSTANCE)) {
      return value != null || !node.checks().required || Validator.acceptsNull(node);
    }
    AtDef def = node.def;
    return switch (def.kind) {
      case FINAL -> primitive(node, value);
      case OBJECT -> object(node, value, top);
      case ARRAY -> array(node, value);
      case UNION -> union(node, value, top);
      case INTERSECTION -> {
        for (AtNode item : def.items) {
          if (!check(item, value, top)) {
            yield false;
          }
        }
        yield true;
      }
      case TUPLE -> {
        if (!(value instanceof List<?> list) || list.size() != def.items.length) {
          yield false;
        }
        for (int i = 0; i < def.items.length; i++) {
          if (!check(def.items[i], list.get(i), false)) {
            yield false;
          }
        }
        yield true;
      }
    };
  }

  private boolean primitive(AtNode node, Object value) {
    AtDef def = node.def;
    if (def.phantom) {
      return true;
    }
    if (def.literal != null) {
      return Js.same(def.literal, value);
    }
    return switch (def.designType) {
      case "string" -> value instanceof String s && string(node.checks(), s);
      case "number" -> value instanceof Number n && number(node.checks(), n.doubleValue());
      case "boolean" -> value instanceof Boolean b && (b || !node.checks().required);
      case "decimal" -> value instanceof String s && Validator.isDecimal(s);
      case "long" -> value instanceof String s && Validator.isLong(s);
      case "null" -> value == null;
      case "undefined" -> value == Undefined.INSTANCE;
      case "any" -> value != Undefined.INSTANCE;
      default -> false;
    };
  }

  private static boolean string(Checks c, String s) {
    if (c.empty) {
      return true;
    }
    if ((c.required && Js.blank(s)) || !size(c.minLength, c.maxLength, s.length())) {
      return false;
    }
    for (Checks.PatternCheck pattern : c.patterns) {
      if (!pattern.regex().test(s)) {
        return false;
      }
    }
    return true;
  }

  private static boolean size(Bound min, Bound max, int size) {
    return (min == null || size >= min.value()) && (max == null || size <= max.value());
  }

  private static boolean number(Checks c, double d) {
    return Double.isFinite(d)
        && (c.empty
            || ((!c.integer || d % 1 == 0)
                && (c.min == null || d >= c.min.value())
                && (c.max == null || d <= c.max.value())
                && (c.exclusiveMin == null || d > c.exclusiveMin.value())
                && (c.exclusiveMax == null || d < c.exclusiveMax.value())));
  }

  private boolean array(AtNode node, Object value) {
    if (!(value instanceof List<?> list) || !items(node.checks(), list, node.def.of)) {
      return false;
    }
    AtNode of = node.def.of;
    for (int i = 0, n = list.size(); i < n; i++) {
      if (!check(of, list.get(i), false)) {
        return false;
      }
    }
    return true;
  }

  private static boolean items(Checks c, List<?> list, AtNode of) {
    if (c.empty) {
      return true;
    }
    if (!size(c.minLength, c.maxLength, list.size())) {
      return false;
    }
    if (c.uniqueItems) {
      Set<String> seen = new HashSet<>();
      String[] keys = Validator.arrayKeys(of);
      for (Object item : list) {
        String key = Validator.itemKey(item, keys);
        if (key != null && !seen.add(key)) {
          return false;
        }
      }
    }
    return true;
  }

  private boolean object(AtNode node, Object value, boolean top) {
    if (!(value instanceof Map<?, ?>)) {
      return false;
    }
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) value;
    Checks c = node.checks();
    if ((c.minKeys != null || c.maxKeys != null)
        && !size(c.minKeys, c.maxKeys, Walk.keptKeys(node, map, options, null))) {
      return false;
    }
    AtDef def = node.def;
    boolean partial = options.partial == Partial.DEEP || (top && options.partial == Partial.TOP);
    int known = 0;
    for (int i = 0; i < def.names.length; i++) {
      AtNode prop = def.props[i];
      if (prop.def.phantom) {
        continue;
      }
      String name = def.names[i];
      Object item = map.get(name);
      if (item == null && !map.containsKey(name)) {
        item = Undefined.INSTANCE;
      } else {
        known++;
      }
      if (item == Undefined.INSTANCE && (partial || prop.optional)) {
        continue;
      }
      if (!check(prop, item, false)) {
        return false;
      }
    }
    if (known == map.size()) {
      return true;
    }
    UnknownProps unknown = Checks.unknownProps(node, options);
    return (unknown == UnknownProps.IGNORE && def.patterns.length == 0)
        || unknown(def, map, unknown);
  }

  /** The keys the type does not declare. */
  private boolean unknown(AtDef def, Map<String, Object> map, UnknownProps unknown) {
    List<String> toStrip = null;
    for (String key : Js.keys(map)) {
      AtNode prop = def.byName.get(key);
      if (prop != null && !prop.def.phantom) {
        continue;
      }
      boolean matched = false;
      boolean passed = false;
      for (AtDef.PropPattern pattern : def.patterns) {
        if (pattern.regex.test(key)) {
          matched = true;
          int kept = strips == null ? 0 : strips.size();
          if (check(pattern.node, map.get(key), false)) {
            passed = true;
            break;
          }
          drop(kept);
        }
      }
      if (matched ? !passed : unknown == UnknownProps.ERROR) {
        return false;
      }
      if (!matched && unknown == UnknownProps.STRIP) {
        toStrip = toStrip == null ? new ArrayList<>() : toStrip;
        toStrip.add(key);
      }
    }
    if (toStrip != null) {
      strips = strips == null ? new ArrayList<>() : strips;
      for (String key : toStrip) {
        strips.add(map);
        strips.add(key);
      }
    }
    return true;
  }

  private void drop(int kept) {
    if (strips != null && strips.size() > kept) {
      strips.subList(kept, strips.size()).clear();
    }
  }

  private boolean union(AtNode node, Object value, boolean top) {
    AtDef def = node.def;
    if (value instanceof Map<?, ?> map) {
      Discriminator disc = def.discriminator();
      if (disc != Discriminator.NONE && map.get(disc.property) != null) {
        // (every other branch rejects the value: it holds this one's literal, or none)
        int picked = disc.pick(map.get(disc.property));
        return picked >= 0 && branch(node, def.items[disc.branches[picked]], value, top);
      }
    }
    for (AtNode item : def.items) {
      if (branch(node, item, value, top)) {
        return true;
      }
      if (unionDepth > 0 && value instanceof Map && ++waste > MAX_WASTE) {
        return false;
      }
    }
    return false;
  }

  private boolean branch(AtNode union, AtNode item, Object value, boolean top) {
    if (waste > MAX_WASTE) {
      return false;
    }
    int kept = strips == null ? 0 : strips.size();
    unionDepth++;
    boolean passed = check(item, value, top);
    unionDepth--;
    if (!passed) {
      drop(kept);
      return false;
    }
    Checks c = union.checks();
    if (c.empty || item.def.literal != null) {
      return true;
    }
    // (the union's own constraints. One that fails makes the walk fail too: it does not go on to
    // the next branch, and neither may this check)
    boolean constrained = constraints(c, item, value);
    if (!constrained) {
      waste = MAX_WASTE + 1;
    }
    return constrained;
  }

  private boolean constraints(Checks c, AtNode item, Object value) {
    if (value instanceof String s) {
      return string(c, s);
    }
    if (value instanceof Number n) {
      return number(c, n.doubleValue());
    }
    if (value instanceof Boolean b) {
      return b || !c.required;
    }
    if (value instanceof List<?> list) {
      return items(c, list, Validator.elementType(item));
    }
    if (value instanceof Map<?, ?>) {
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) value;
      return (c.minKeys == null && c.maxKeys == null)
          || size(c.minKeys, c.maxKeys, Walk.keptKeys(item, map, options, null));
    }
    return true;
  }
}
