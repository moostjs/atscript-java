package dev.atscript;

import dev.atscript.internal.JsValues;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** The JavaScript behaviour Atscript's messages and payloads are defined by. */
final class Js {
  private Js() {}

  /** {@code String(number)}. */
  static String number(double d) {
    return JsValues.number(d);
  }

  /** {@code String(value)}. */
  static String string(Object value) {
    return JsValues.string(value);
  }

  /** The type name an error reports: {@code array} for arrays, else {@code typeof}. */
  static String typeOf(Object value) {
    if (value instanceof String) {
      return "string";
    }
    if (value instanceof Number) {
      return "number";
    }
    if (value instanceof Boolean) {
      return "boolean";
    }
    if (value instanceof List) {
      return "array";
    }
    return value == Undefined.INSTANCE ? "undefined" : "object";
  }

  /** {@code ===} of a literal and a value. */
  static boolean same(Object literal, Object value) {
    if (literal instanceof Number a) {
      return value instanceof Number b && a.doubleValue() == b.doubleValue();
    }
    return literal == null ? value == null : literal.equals(value);
  }

  /** Whether a string is empty after {@code trim()}. */
  static boolean blank(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (!isSpace(s.charAt(i))) {
        return false;
      }
    }
    return true;
  }

  /** JavaScript white space and line terminators ({@code \s}, {@code trim()}). */
  static boolean isSpace(char c) {
    return JsValues.isSpace(c);
  }

  /** {@code Object.keys()}: integer keys first, ascending; then the others as inserted. */
  static Collection<String> keys(Map<String, ?> object) {
    return JsValues.keys(object);
  }
}
