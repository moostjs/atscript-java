package dev.atscript.db;

import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.regex.Pattern;

/** Numbers and their texts, read as the TypeScript side reads them. */
final class Numbers {
  static final double MAX_SAFE = 9007199254740991.0;

  private static final Pattern DECIMAL =
      Pattern.compile("[+-]?(?:\\d+(?:\\.\\d*)?|\\.\\d+)(?:[eE][+-]?\\d+)?");
  private static final Pattern OTHER_RADIX = Pattern.compile("0[xXoObB][0-9a-fA-F]+");
  private static final Pattern DECIMAL_LITERAL =
      Pattern.compile("[+-]?(?:\\d+\\.?\\d*|\\.\\d+)(?:[eE][+-]?\\d+)?");
  private static final Pattern INTEGER = Pattern.compile("[+-]?\\d+");
  private static final BigInteger LONG_MIN = BigInteger.valueOf(Long.MIN_VALUE);
  private static final BigInteger LONG_MAX = BigInteger.valueOf(Long.MAX_VALUE);

  private Numbers() {}

  /** Without the white space around it, as JavaScript sees white space. */
  static String trim(String text) {
    int from = 0;
    int to = text.length();
    while (from < to && JsValues.isSpace(text.charAt(from))) {
      from++;
    }
    while (to > from && JsValues.isSpace(text.charAt(to - 1))) {
      to--;
    }
    return text.substring(from, to);
  }

  static boolean isDecimalText(String text) {
    return DECIMAL.matcher(trim(text)).matches();
  }

  static boolean isIntegerText(String text) {
    return INTEGER.matcher(trim(text)).matches();
  }

  static boolean isFiniteText(String text) {
    return Double.isFinite(Double.parseDouble(trim(text)));
  }

  static boolean isIntegral(Number n) {
    double d = n.doubleValue();
    return !Double.isInfinite(d) && d == Math.rint(d);
  }

  /** A Long for a safe integer, else a Double, as query values are. */
  static Number number(double d) {
    return d == Math.rint(d) && Math.abs(d) <= MAX_SAFE ? (Number) (long) d : (Number) d;
  }

  /** The number a numeric text denotes; any other value as it is. */
  static Object toNumber(Object value) {
    return value instanceof String text && isDecimalText(text)
        ? number(Double.parseDouble(trim(text)))
        : value;
  }

  /** The canonical text of a 64-bit integer, or null when the value is none. */
  static String longText(Object value) {
    if (value instanceof Number n) {
      return isIntegral(n) && Math.abs(n.doubleValue()) <= MAX_SAFE
          ? Long.toString(n.longValue())
          : null;
    }
    if (!(value instanceof String text) || !isIntegerText(text)) {
      return null;
    }
    BigInteger n = integer(text);
    return n.compareTo(LONG_MIN) < 0 || n.compareTo(LONG_MAX) > 0 ? null : n.toString();
  }

  /** The integer an integer text or a whole number denotes, else null. */
  static BigInteger integer(Object value) {
    if (value instanceof Number n) {
      return isIntegral(n) ? new BigDecimal(n.doubleValue()).toBigIntegerExact() : null;
    }
    return value instanceof String text && isIntegerText(text)
        ? new BigInteger(trim(text))
        : null;
  }

  /** A number as decimal text without an exponent. */
  static String decimalText(Number n) {
    return new BigDecimal(JsValues.number(n.doubleValue())).toPlainString();
  }

  /** What {@code Number(value)} is in JavaScript; NaN for what is no number there. */
  static double ofJs(Object value) {
    if (value instanceof Number n) {
      return n.doubleValue();
    }
    if (!(value instanceof String given)) {
      return value == null || value.equals(false) ? 0 : value.equals(true) ? 1 : Double.NaN;
    }
    String text = trim(given);
    if (text.isEmpty()) {
      return 0;
    }
    if (OTHER_RADIX.matcher(text).matches()) {
      int radix = switch (text.charAt(1) | 0x20) { case 'x' -> 16; case 'o' -> 8; default -> 2; };
      try {
        return new BigInteger(text.substring(2), radix).doubleValue();
      } catch (NumberFormatException e) {
        return Double.NaN;
      }
    }
    return DECIMAL_LITERAL.matcher(text).matches() ? Double.parseDouble(text) : Double.NaN;
  }
}
