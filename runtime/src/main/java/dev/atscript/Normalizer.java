package dev.atscript;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Applies {@code @normalize.trim}, {@code @normalize.lowercase} and {@code @normalize.uppercase} to
 * a plain JSON value, in that order. Follows the TypeScript runtime step by step.
 *
 * <p>Never changes the value passed: what differs is copied, the rest is shared, and a value with
 * nothing to change comes back as it is. It does not validate; run the {@link Validator} on the
 * result. A union changes a value only when it does not matter, or validation tells, which branch
 * takes it.
 */
public final class Normalizer {
  private static final int TRIM = 1;
  private static final int LOWERCASE = 2;
  private static final int UPPERCASE = 4;
  private static final int OWN = TRIM | LOWERCASE | UPPERCASE;

  /** The type, or one its values reach, has normalizers. */
  private static final int REACHES = 8;

  private static final int KNOWN = 16;

  /** The type cannot take the value. */
  private static final Object NO_MATCH = new Object();

  /** A result for one input object; the next one is of the same object. */
  private record Known(AtDef def, int flags, Object result, Known next) {}

  private final Object root;
  private final ValidatorOptions options;
  private ValidatorOptions judging;
  private Map<Object, Known> memo;

  /** Open types that walk their value more than once: results are remembered below them. */
  private int repeating;

  private Normalizer(Object root, ValidatorOptions options) {
    this.root = root;
    this.options = options;
  }

  /** The value in the form its type declares; the same object when nothing changes. */
  public static Object normalize(AtNode type, Object value) {
    return normalize(type, value, ValidatorOptions.DEFAULT);
  }

  /**
   * {@link #normalize(AtNode, Object)} for a value that will be validated with {@code options}: the
   * branches of an ambiguous union are judged with them.
   */
  public static Object normalize(AtNode type, Object value, ValidatorOptions options) {
    return hasNormalizers(type) ? new Normalizer(value, options).item(type, value) : value;
  }

  /** Whether {@link #normalize} can change a value of the type. Decided once per type. */
  public static boolean hasNormalizers(AtNode type) {
    return (known(type) & REACHES) != 0;
  }

  // Which types have normalizers

  private static int known(AtNode node) {
    int known = node.normalizers;
    return known != 0 ? known : scan(node);
  }

  /** Decides every type {@code root} reaches: from those with normalizers back to their parents. */
  private static int scan(AtNode root) {
    Map<AtNode, List<AtNode>> parents = new IdentityHashMap<>();
    ArrayDeque<AtNode> todo = new ArrayDeque<>();
    ArrayDeque<AtNode> marked = new ArrayDeque<>();
    parents.put(root, new ArrayList<>());
    todo.push(root);
    while (!todo.isEmpty()) {
      AtNode node = todo.pop();
      if (own(node) != 0) {
        marked.push(node);
      }
      for (AtNode child : children(node.def)) {
        List<AtNode> of = parents.get(child);
        if (of == null) {
          of = new ArrayList<>();
          parents.put(child, of);
          todo.push(child);
        }
        of.add(node);
      }
    }
    Set<AtNode> reaching = Collections.newSetFromMap(new IdentityHashMap<>());
    while (!marked.isEmpty()) {
      AtNode node = marked.pop();
      if (reaching.add(node)) {
        parents.get(node).forEach(marked::push);
      }
    }
    for (AtNode node : parents.keySet()) {
      node.normalizers = KNOWN | own(node) | (reaching.contains(node) ? REACHES : 0);
    }
    return root.normalizers;
  }

  private static List<AtNode> children(AtDef def) {
    return switch (def.kind) {
      case FINAL -> List.of();
      case OBJECT -> {
        List<AtNode> out = new ArrayList<>(List.of(def.props));
        for (AtDef.PropPattern pattern : def.patterns) {
          out.add(pattern.node);
        }
        yield out;
      }
      case ARRAY -> List.of(def.of);
      case UNION, INTERSECTION, TUPLE -> List.of(def.items);
    };
  }

  private static int own(AtNode node) {
    Map<String, Object> m = node.metadata;
    return (Checks.truthy(m.get("normalize.trim")) ? TRIM : 0)
        | (Checks.truthy(m.get("normalize.lowercase")) ? LOWERCASE : 0)
        | (Checks.truthy(m.get("normalize.uppercase")) ? UPPERCASE : 0);
  }

  // The walk

  /**
   * The normalized value, or NO_MATCH when its kind does not fit the type. {@code inherited}: the
   * normalizers of the unions and intersections the type is a member of.
   */
  private Object walk(AtNode node, Object value, int inherited) {
    if (value == null || value == Undefined.INSTANCE) {
      return value;
    }
    int known = known(node);
    if (inherited == 0 && (known & REACHES) == 0) {
      return takes(node.def, value) ? value : NO_MATCH;
    }
    int flags = inherited | (known & OWN);
    AtDef def = node.def;
    return switch (def.kind) {
      case FINAL -> {
        Object out =
            value instanceof String s && "string".equals(def.designType) ? apply(s, flags) : value;
        // (a literal takes only its own value: that picks the branch of 'a' | 'b')
        yield takes(def, out) ? out : NO_MATCH;
      }
      case OBJECT -> value instanceof Map<?, ?> map ? object(def, map) : NO_MATCH;
      case ARRAY -> value instanceof List<?> list ? items(list, def.of, null) : NO_MATCH;
      case TUPLE ->
          value instanceof List<?> list && list.size() == def.items.length
              ? items(list, null, def.items)
              : NO_MATCH;
      case UNION -> {
        Known earlier = recall(value, def, flags);
        yield earlier != null
            ? earlier.result
            : remember(value, def, flags, union(def, value, flags));
      }
      case INTERSECTION -> intersection(def, value, flags);
    };
  }

  /** A property, an item or the value itself: as it is where the type cannot take it. */
  private Object item(AtNode node, Object input) {
    if (!hasNormalizers(node)) {
      return input;
    }
    Object out = walk(node, input, 0);
    // (an equal string is no change)
    return out == NO_MATCH || (out instanceof String && out.equals(input)) ? input : out;
  }

  private Object object(AtDef def, Map<?, ?> value) {
    Known earlier = recall(value, def, 0);
    return earlier != null ? earlier.result : remember(value, def, 0, props(def, value));
  }

  private Object props(AtDef def, Map<?, ?> value) {
    @SuppressWarnings("unchecked")
    Map<String, Object> map = (Map<String, Object>) value;
    Map<String, Object> out = null;
    for (Map.Entry<String, Object> entry : map.entrySet()) {
      AtNode prop = prop(def, entry.getKey());
      if (prop == null) {
        continue;
      }
      Object input = entry.getValue();
      Object mapped = item(prop, input);
      if (mapped != input) {
        if (out == null) {
          out = new LinkedHashMap<>(map);
        }
        out.put(entry.getKey(), mapped);
      } else if (input != null && input != Undefined.INSTANCE && literal(prop.def, input) < 0) {
        // (kind: 'cat' with another value: the object is not this type)
        return NO_MATCH;
      }
    }
    return out != null ? out : map;
  }

  private static AtNode prop(AtDef def, String key) {
    AtNode prop = def.byName.get(key);
    if (prop != null) {
      return prop;
    }
    for (AtDef.PropPattern pattern : def.patterns) {
      if (pattern.regex.test(key)) {
        return pattern.node;
      }
    }
    return null;
  }

  /**
   * For a literal, or a union of literals and null: 1 when it holds the value, -1 when not. 0 for
   * any other type.
   */
  private static int literal(AtDef def, Object value) {
    if (def.kind == AtDef.Kind.FINAL) {
      return def.literal == null ? 0 : Js.same(def.literal, value) ? 1 : -1;
    }
    if (def.kind != AtDef.Kind.UNION) {
      return 0;
    }
    int found = 0;
    for (AtNode item : def.items) {
      if ("null".equals(item.def.designType) || "undefined".equals(item.def.designType)) {
        continue;
      }
      int inner = literal(item.def, value);
      if (inner == 0) {
        return 0;
      }
      found = found == 1 ? 1 : inner;
    }
    return found;
  }

  /** The items of an array, all of type {@code of}, or of a tuple. */
  private Object items(List<?> list, AtNode of, AtNode[] each) {
    List<Object> out = null;
    for (int i = 0, n = list.size(); i < n; i++) {
      Object input = list.get(i);
      Object mapped = item(each == null ? of : each[i], input);
      if (mapped != input) {
        if (out == null) {
          out = new ArrayList<>(list);
        }
        out.set(i, mapped);
      }
    }
    return out != null ? out : list;
  }

  private Object intersection(AtDef def, Object value, int flags) {
    boolean repeats = repeats(def.items);
    repeating += repeats ? 1 : 0;
    Object out = value;
    for (AtNode item : def.items) {
      out = walk(item, out, flags);
      if (out == NO_MATCH) {
        break;
      }
    }
    repeating -= repeats ? 1 : 0;
    return out;
  }

  /** Whether a type is taken by its kind alone. */
  private static boolean takes(AtDef def, Object value) {
    return switch (def.kind) {
      case FINAL ->
          def.phantom
              || switch (def.designType) {
                case "string" -> value instanceof String && holds(def, value);
                case "number" -> value instanceof Number && holds(def, value);
                case "boolean" -> value instanceof Boolean && holds(def, value);
                case "decimal", "long" -> value instanceof String;
                case "any" -> true;
                default -> false;
              };
      case OBJECT -> value instanceof Map;
      case ARRAY -> value instanceof List;
      case TUPLE -> value instanceof List<?> list && list.size() == def.items.length;
      case UNION -> {
        for (AtNode item : def.items) {
          if (takes(item.def, value)) {
            yield true;
          }
        }
        yield false;
      }
      case INTERSECTION -> {
        for (AtNode item : def.items) {
          if (!takes(item.def, value)) {
            yield false;
          }
        }
        yield true;
      }
    };
  }

  private static boolean holds(AtDef def, Object value) {
    return def.literal == null || Js.same(def.literal, value);
  }

  // Unions

  /** The result every branch that can take the value agrees on, or that their validators pick. */
  private Object union(AtDef def, Object value, int flags) {
    AtNode[] items = def.items;
    if (value instanceof Map<?, ?> map) {
      Discriminator disc = def.discriminator();
      int picked = disc == Discriminator.NONE ? -1 : disc.pick(map.get(disc.property));
      if (picked >= 0) {
        return walk(items[disc.branches[picked]], value, flags);
      }
    }
    boolean repeats = !(value instanceof String) && repeats(items);
    repeating += repeats ? 1 : 0;
    Object first = NO_MATCH;
    int firstAt = 0;
    Object[] results = null;
    boolean agreed = true;
    for (int i = 0; i < items.length; i++) {
      Object out = walk(items[i], value, flags);
      if (out == NO_MATCH) {
        continue;
      }
      if (first == NO_MATCH) {
        first = out;
        firstAt = i;
        continue;
      }
      if (results == null) {
        results = new Object[items.length];
        results[firstAt] = first;
      }
      results[i] = out;
      agreed = agreed && out.equals(first);
    }
    repeating -= repeats ? 1 : 0;
    return agreed ? first : judge(items, results, value == root);
  }

  /** The one result of the branches whose own validator accepts theirs, else NO_MATCH. */
  private Object judge(AtNode[] items, Object[] results, boolean top) {
    if (judging == null) {
      judging = options.errorLimit(1);
      if (options.unknownProps == ValidatorOptions.UnknownProps.STRIP) {
        // (the results share objects with the input: nothing may be removed)
        judging = judging.unknownProps(ValidatorOptions.UnknownProps.IGNORE);
      }
    }
    ValidatorOptions judge = judging;
    if (!top && judge.partial == ValidatorOptions.Partial.TOP) {
      judge = judge.partial(ValidatorOptions.Partial.NONE);
    }
    Object accepted = NO_MATCH;
    for (int i = 0; i < items.length; i++) {
      Object result = results[i];
      if (result == null || !items[i].validator(judge).isValid(result)) {
        continue;
      }
      if (accepted == NO_MATCH) {
        accepted = result;
      } else if (!accepted.equals(result)) {
        return NO_MATCH;
      }
    }
    return accepted;
  }

  // Remembered results. A recursive union tries every branch at every level: without them that is
  // exponential in the depth of the value.

  /** Whether more than one member can walk into the same object. */
  private static boolean repeats(AtNode[] items) {
    int count = 0;
    for (AtNode item : items) {
      count += item.def.kind == AtDef.Kind.FINAL ? 0 : 1;
    }
    return count > 1;
  }

  private Known recall(Object value, AtDef def, int flags) {
    if (repeating == 0 || memo == null) {
      return null;
    }
    Known known = memo.get(value);
    while (known != null && (known.def != def || known.flags != flags)) {
      known = known.next;
    }
    return known;
  }

  private Object remember(Object value, AtDef def, int flags, Object result) {
    if (repeating > 0 && !(value instanceof String)) {
      memo = memo == null ? new IdentityHashMap<>() : memo;
      memo.put(value, new Known(def, flags, result, memo.get(value)));
    }
    return result;
  }

  // Strings

  private static String apply(String s, int flags) {
    String out = s;
    if ((flags & TRIM) != 0) {
      out = trim(out);
    }
    if ((flags & LOWERCASE) != 0) {
      out = lower(out);
    }
    if ((flags & UPPERCASE) != 0) {
      out = out.toUpperCase(Locale.ROOT);
    }
    return out;
  }

  /** {@code trim()}: strips other characters than Java's trim() and strip(). */
  private static String trim(String s) {
    int start = 0;
    int end = s.length();
    while (start < end && Js.isSpace(s.charAt(start))) {
      start++;
    }
    while (end > start && Js.isSpace(s.charAt(end - 1))) {
      end--;
    }
    return s.substring(start, end);
  }

  /** {@code toLowerCase()}. Java finds the end of a word, for a sigma, in another way. */
  private static String lower(String s) {
    int at = s.indexOf('\u03A3');
    if (at < 0) {
      return s.toLowerCase(Locale.ROOT);
    }
    StringBuilder out = new StringBuilder(s);
    for (; at >= 0; at = s.indexOf('\u03A3', at + 1)) {
      out.setCharAt(at, casedBefore(s, at) && !casedAfter(s, at + 1) ? '\u03C2' : '\u03C3');
    }
    return out.toString().toLowerCase(Locale.ROOT);
  }

  private static boolean casedBefore(String s, int i) {
    while (i > 0) {
      int c = s.codePointBefore(i);
      if (!caseIgnorable(c)) {
        return cased(c);
      }
      i -= Character.charCount(c);
    }
    return false;
  }

  private static boolean casedAfter(String s, int i) {
    while (i < s.length()) {
      int c = s.codePointAt(i);
      if (!caseIgnorable(c)) {
        return cased(c);
      }
      i += Character.charCount(c);
    }
    return false;
  }

  /** Unicode's {@code Cased}. */
  private static boolean cased(int c) {
    return Character.isLowerCase(c) || Character.isUpperCase(c) || Character.isTitleCase(c);
  }

  /** Unicode's {@code Case_Ignorable}: marks, modifiers and the punctuation inside words. */
  private static boolean caseIgnorable(int c) {
    return switch (Character.getType(c)) {
      case Character.NON_SPACING_MARK,
              Character.ENCLOSING_MARK,
              Character.FORMAT,
              Character.MODIFIER_LETTER,
              Character.MODIFIER_SYMBOL ->
          true;
      default ->
          "'.:\u00B7\u0387\u055F\u05F4\u2018\u2019\u2024\u2027\uFE13\uFE52\uFE55\uFF07\uFF0E\uFF1A"
                  .indexOf(c)
              >= 0;
    };
  }
}
