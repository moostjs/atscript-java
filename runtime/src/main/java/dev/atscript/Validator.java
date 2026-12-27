package dev.atscript;

import dev.atscript.internal.JsValues;
import java.util.List;
import java.util.Map;

/**
 * Checks plain JSON values ({@code Map}, {@code List}, {@code String}, {@code Number}, {@code
 * Boolean}, {@code null}) against a type. Validate before binding to a record: only the plain value
 * tells a missing property from {@code null}.
 *
 * <p>Immutable: one validator serves any number of threads.
 */
public final class Validator {
  final AtNode type;
  final ValidatorOptions options;

  Validator(AtNode type, ValidatorOptions options) {
    this.type = type;
    this.options = options;
  }

  /** The errors of a value; empty when it is valid. */
  public List<ValidationError> validate(Object value) {
    return validate(value, null);
  }

  /** {@link #validate(Object)}, with something for the plugins to read. */
  public List<ValidationError> validate(Object value, Object context) {
    if (FastCheck.applies(options) && new FastCheck(options).passes(type, value)) {
      return List.of();
    }
    return new Walk(this, context).run(value);
  }

  /** Whether a value is valid. */
  public boolean isValid(Object value) {
    return validate(value).isEmpty();
  }

  /** {@link #isValid} without removing anything, whatever the options or the type say of unknown keys. */
  boolean judges(Object value) {
    return FastCheck.applies(options) && new FastCheck(options).check(type, value)
        || new Walk(this, null).passes(value);
  }

  /**
   * Returns the value when it is valid.
   *
   * @throws ValidationException when it is not
   */
  public <T> T require(T value) {
    List<ValidationError> errors = validate(value);
    if (!errors.isEmpty()) {
      throw new ValidationException(errors);
    }
    return value;
  }

  /** The keys to remove from passed objects ({@code object, key, …}). */
  static void strip(List<Object> strips) {
    for (int i = 0; i < strips.size(); i += 2) {
      ((Map<?, ?>) strips.get(i)).remove(strips.get(i + 1));
    }
  }

  /** Whether {@code null} is a value of the type itself. */
  static boolean acceptsNull(AtNode node) {
    AtDef def = node.def;
    if (def.kind == AtDef.Kind.UNION) {
      for (AtNode item : def.items) {
        if (item.optional || acceptsNull(item)) {
          return true;
        }
      }
    }
    return "null".equals(def.designType) || "any".equals(def.designType);
  }

  static boolean isDecimal(String s) {
    int i = !s.isEmpty() && (s.charAt(0) == '+' || s.charAt(0) == '-') ? 1 : 0;
    int end = digits(s, i);
    if (end == i) {
      return false;
    }
    if (end == s.length()) {
      return true;
    }
    return s.charAt(end) == '.' && end + 1 < s.length() && digits(s, end + 1) == s.length();
  }

  private static int digits(String s, int i) {
    while (i < s.length() && s.charAt(i) >= '0' && s.charAt(i) <= '9') {
      i++;
    }
    return i;
  }

  static boolean isLong(String s) {
    int first = s.startsWith("-") ? 1 : 0;
    if (s.equals("0")) {
      return true;
    }
    if (s.length() == first
        || s.length() > first + 19
        || s.charAt(first) == '0'
        || digits(s, first) != s.length()) {
      return false;
    }
    try {
      Long.parseLong(s);
      return true;
    } catch (NumberFormatException e) {
      return false;
    }
  }

  /** The names of the {@code @expect.array.key} properties of an element type. */
  static String[] arrayKeys(AtNode of) {
    if (of == null || of.def.kind != AtDef.Kind.OBJECT) {
      return new String[0];
    }
    return of.def.propNames().stream()
        .filter(name -> of.def.prop(name).checks().arrayKey)
        .toArray(String[]::new);
  }

  /** What makes an array item equal to another, but for the order of keys; null for one without a key. */
  static String itemKey(Object item, String[] keys) {
    if (keys.length == 0) {
      return JsValues.canonical(item);
    }
    if (!(item instanceof Map<?, ?> map)) {
      return null;
    }
    StringBuilder out = new StringBuilder();
    for (String key : keys) {
      if (!map.containsKey(key)) {
        return null;
      }
      out.append(JsValues.canonical(map.get(key)));
      out.append("\u25BC\u21A9");
    }
    return out.toString();
  }

  /** The element type of the array a union branch holds. */
  static AtNode elementType(AtNode branch) {
    if (branch.def.kind == AtDef.Kind.ARRAY) {
      return branch.def.of;
    }
    if (branch.def.kind == AtDef.Kind.UNION) {
      for (AtNode item : branch.def.items) {
        AtNode of = elementType(item);
        if (of != null) {
          return of;
        }
      }
    }
    return null;
  }
}
