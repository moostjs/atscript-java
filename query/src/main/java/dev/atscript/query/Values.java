package dev.atscript.query;

import dev.atscript.Undefined;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** How JavaScript reads the plain values a query is made of. */
final class Values {
  static final double MAX_SAFE_INTEGER = 9007199254740991.0;

  /** Literals this short hold at most 15 digits, which a double keeps exactly. */
  private static final int ALWAYS_EXACT_LENGTH = 15;

  private Values() {}

  /** A property, or {@link Undefined#INSTANCE} when the object has none. */
  static Object get(Map<String, ?> object, String key) {
    Object value = object.get(key);
    return value != null || object.containsKey(key) ? value : Undefined.INSTANCE;
  }

  static boolean defined(Object value) {
    return value != Undefined.INSTANCE;
  }

  /** The value as an object literal, or null when it is anything else. */
  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object value) {
    return value instanceof Map && !(value instanceof Insights) ? (Map<String, Object>) value : null;
  }

  /** The value as an array; empty when it is none. */
  static List<?> list(Object value) {
    return value instanceof List<?> list ? list : List.of();
  }

  /** {@code Object.keys()} of any value: a list and a string have their indices. */
  static Collection<String> keys(Object value) {
    Map<String, Object> object = object(value);
    if (object != null) {
      return JsValues.keys(object);
    }
    int length =
        value instanceof List<?> list ? list.size() : value instanceof String s ? s.length() : 0;
    List<String> out = new ArrayList<>(length);
    for (int i = 0; i < length; i++) {
      out.add(Integer.toString(i));
    }
    return out;
  }

  /** {@code value[key]} for a key of {@link #keys}. */
  static Object member(Object value, String key) {
    if (value instanceof List<?> list) {
      return list.get(Integer.parseInt(key));
    }
    return value instanceof String s
        ? String.valueOf(s.charAt(Integer.parseInt(key)))
        : object(value).get(key);
  }

  static boolean truthy(Object value) {
    if (value instanceof Boolean b) {
      return b;
    }
    if (value instanceof Number n) {
      double d = n.doubleValue();
      return d != 0 && d == d;
    }
    return value != null && defined(value) && !value.equals("");
  }

  /** The value as a key of a JavaScript Set or Map: objects and arrays are equal only to themselves. */
  static Object setKey(Object value) {
    if (value instanceof Number n) {
      return n.doubleValue() + 0.0;
    }
    return value instanceof Map || value instanceof List ? new Same(value) : value;
  }

  private record Same(Object value) {
    @Override
    public boolean equals(Object other) {
      return other instanceof Same same && same.value == value;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(value);
    }
  }

  /** An object literal of one property. */
  static Map<String, Object> entry(String key, Object value) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(key, value);
    return out;
  }

  /** A JavaScript number: a Long when it is a safe integer, else a Double. */
  static Number number(double d) {
    return d == Math.rint(d) && Math.abs(d) <= MAX_SAFE_INTEGER
        ? (Number) Long.valueOf((long) d)
        : Double.valueOf(d);
  }

  /** Whether the value is a number equal to {@code expected}. */
  static boolean is(Object value, int expected) {
    return value instanceof Number n && n.doubleValue() == expected;
  }

  /**
   * The value of an unquoted number literal: the number when a double holds the literal exactly,
   * else its text. An integer must be safe; a fraction must read back as the same digits, trailing
   * zeros aside.
   */
  static Object literal(String text) {
    double d = Double.parseDouble(text);
    if (text.length() <= ALWAYS_EXACT_LENGTH) {
      return number(d);
    }
    int point = text.indexOf('.');
    int end = text.length();
    if (point >= 0) {
      while (text.charAt(end - 1) == '0') {
        end--;
      }
    }
    if (point < 0 || end == point + 1) {
      return Math.abs(d) <= MAX_SAFE_INTEGER ? number(d) : text;
    }
    boolean exact = !Double.isInfinite(d) && plain(d).equals(text.substring(0, end));
    return exact ? number(d) : text;
  }

  /** The shortest digits of a number, without an exponent. */
  private static String plain(double d) {
    String s = JsValues.number(d);
    return s.indexOf('e') < 0 ? s : new BigDecimal(s).toPlainString();
  }

  /** {@code Number(text)}. */
  static Number toNumber(String text) {
    int from = 0;
    int to = text.length();
    while (from < to && JsValues.isSpace(text.charAt(from))) {
      from++;
    }
    while (to > from && JsValues.isSpace(text.charAt(to - 1))) {
      to--;
    }
    String s = text.substring(from, to);
    if (s.isEmpty()) {
      return 0L;
    }
    int radix = s.length() > 2 && s.charAt(0) == '0' ? radix(s.charAt(1)) : 10;
    if (radix != 10) {
      for (int i = 2; i < s.length(); i++) {
        if (s.charAt(i) > 127 || Character.digit(s.charAt(i), radix) < 0) {
          return Double.NaN;
        }
      }
      int zeros = 2;
      while (zeros < s.length() && s.charAt(zeros) == '0') {
        zeros++;
      }
      // (BigInteger reads long texts in quadratic time, and these are past any double)
      return s.length() - zeros > 1100
          ? Double.POSITIVE_INFINITY
          : number(new BigInteger("0" + s.substring(zeros), radix).doubleValue());
    }
    boolean signed = s.charAt(0) == '-' || s.charAt(0) == '+';
    if (s.startsWith("Infinity", signed ? 1 : 0) && s.length() == (signed ? 9 : 8)) {
      return s.charAt(0) == '-' ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
    }
    return decimal(s, signed ? 1 : 0) ? number(Double.parseDouble(s)) : Double.NaN;
  }

  private static int radix(char c) {
    return switch (c) {
      case 'x', 'X' -> 16;
      case 'o', 'O' -> 8;
      case 'b', 'B' -> 2;
      default -> 10;
    };
  }

  /** Whether the text from {@code i} is a decimal number. (Java also reads {@code 1d} and {@code NaN}.) */
  private static boolean decimal(String s, int i) {
    int end = digits(s, i);
    int count = end - i;
    if (end < s.length() && s.charAt(end) == '.') {
      int fraction = end + 1;
      end = digits(s, fraction);
      count += end - fraction;
    }
    if (count == 0) {
      return false;
    }
    if (end < s.length() && (s.charAt(end) == 'e' || s.charAt(end) == 'E')) {
      int exponent = end + 1;
      if (exponent < s.length() && (s.charAt(exponent) == '+' || s.charAt(exponent) == '-')) {
        exponent++;
      }
      end = digits(s, exponent);
      if (end == exponent) {
        return false;
      }
    }
    return end == s.length();
  }

  /** The end of the run of digits at {@code i}. */
  static int digits(String s, int i) {
    while (i < s.length() && digit(s.charAt(i))) {
      i++;
    }
    return i;
  }

  static boolean digit(char c) {
    return c >= '0' && c <= '9';
  }

  /** {@code \w} */
  static boolean word(char c) {
    return digit(c) || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '_';
  }

  /** {@code [\w.]} */
  static boolean path(char c) {
    return word(c) || c == '.';
  }

  /** Whether the whole text is {@code \w+}. */
  static boolean isWord(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (!word(s.charAt(i))) {
        return false;
      }
    }
    return !s.isEmpty();
  }

  /** Whether the whole text is {@code [\w.]+}. */
  static boolean isPath(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (!path(s.charAt(i))) {
        return false;
      }
    }
    return !s.isEmpty();
  }

  /** Whether the whole text is {@code [A-Za-z_][\w.]*}: a name in an expression. */
  static boolean isName(String s) {
    return isPath(s) && !digit(s.charAt(0)) && s.charAt(0) != '.';
  }

  /** Whether the whole text is {@code [A-Za-z_]\w*}: an output alias. */
  static boolean isIdentifier(String s) {
    return isWord(s) && !digit(s.charAt(0));
  }
}
