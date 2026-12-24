package dev.atscript.internal;

import dev.atscript.AtJson;
import dev.atscript.Undefined;
import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** JavaScript's text of values and its key order, for the Atscript modules. Not a public API. */
public final class JsValues {
  private JsValues() {}

  /** {@code String(number)}. */
  public static String number(double d) {
    if (d != d) {
      return "NaN";
    }
    if (Double.isInfinite(d)) {
      return d > 0 ? "Infinity" : "-Infinity";
    }
    if (d == Math.rint(d) && Math.abs(d) < 9.007199254740992E15) {
      return Long.toString((long) d);
    }
    if (d < 0) {
      return "-" + number(-d);
    }
    BigDecimal digits = shortest(d);
    String s = digits.unscaledValue().toString();
    int k = s.length();
    int n = k - digits.scale();
    if (k <= n && n <= 21) {
      return s + "0".repeat(n - k);
    }
    if (0 < n && n <= 21) {
      return s.substring(0, n) + "." + s.substring(n);
    }
    if (-6 < n && n <= 0) {
      return "0." + "0".repeat(-n) + s;
    }
    String exponent = (n - 1 < 0 ? "-" : "+") + Math.abs(n - 1);
    return (k == 1 ? s : s.charAt(0) + "." + s.substring(1)) + "e" + exponent;
  }

  /** The shortest digits that read back as {@code d} (Double.toString gives more before JDK 19). */
  private static BigDecimal shortest(double d) {
    BigDecimal best = new BigDecimal(Double.toString(d)).stripTrailingZeros();
    BigDecimal exact = new BigDecimal(d);
    for (int p = best.precision() - 1; p > 0; p--) {
      BigDecimal shorter = exact.round(new MathContext(p, RoundingMode.HALF_EVEN));
      if (shorter.doubleValue() != d) {
        break;
      }
      best = shorter.stripTrailingZeros();
    }
    return best;
  }

  /** {@code String(value)}. */
  public static String string(Object value) {
    if (value instanceof Number n) {
      return number(n.doubleValue());
    }
    if (value instanceof List<?> list) {
      StringBuilder out = new StringBuilder();
      for (int i = 0; i < list.size(); i++) {
        Object item = list.get(i);
        out.append(i > 0 ? "," : "");
        out.append(item == null || item == Undefined.INSTANCE ? "" : string(item));
      }
      return out.toString();
    }
    return value instanceof Map ? "[object Object]" : String.valueOf(value);
  }

  /** JavaScript white space and line terminators ({@code \s}, {@code trim()}). */
  public static boolean isSpace(char c) {
    return (c >= 9 && c <= 13)
        || c == ' '
        || c == 0xA0
        || c == 0x1680
        || (c >= 0x2000 && c <= 0x200A)
        || c == 0x2028
        || c == 0x2029
        || c == 0x202F
        || c == 0x205F
        || c == 0x3000
        || c == 0xFEFF;
  }

  /** {@code Object.keys()}: integer keys first, ascending; then the others as inserted. */
  public static Collection<String> keys(Map<String, ?> object) {
    boolean plain = true;
    for (String key : object.keySet()) {
      if (index(key) >= 0) {
        plain = false;
        break;
      }
    }
    if (plain) {
      return object.keySet();
    }
    List<String> out = new ArrayList<>();
    for (String key : object.keySet()) {
      if (index(key) >= 0) {
        out.add(key);
      }
    }
    out.sort((a, b) -> Long.compare(index(a), index(b)));
    for (String key : object.keySet()) {
      if (index(key) < 0) {
        out.add(key);
      }
    }
    return out;
  }

  /** The array index a key is ({@code 0} to {@code 2^32 - 2}, canonical), or -1. */
  private static long index(String key) {
    int length = key.length();
    if (length == 0 || length > 10 || (length > 1 && key.charAt(0) == '0')) {
      return -1;
    }
    long n = 0;
    for (int i = 0; i < length; i++) {
      char c = key.charAt(i);
      if (c < '0' || c > '9') {
        return -1;
      }
      n = n * 10 + (c - '0');
    }
    return n < 4294967295L ? n : -1;
  }

  /** The JSON of a value, the same for equal values whatever the order of their keys. */
  public static String canonical(Object value) {
    return AtJson.write(sorted(value));
  }

  private static Object sorted(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(JsValues::sorted).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new TreeMap<>();
      map.forEach((key, item) -> out.put((String) key, sorted(item)));
      return out;
    }
    return value;
  }
}
