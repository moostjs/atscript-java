package dev.atscript;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * JSON as {@code JSON.parse} and {@code JSON.stringify} read and write it, over plain values:
 * {@code Map<String, Object>}, {@code List<Object>}, {@code String}, {@code Number}, {@code
 * Boolean} and {@code null}. Output is byte-identical to the TypeScript runtime's.
 */
public final class AtJson {
  private static final int MAX_DEPTH = 1000;

  private final String text;
  private int at;
  private int depth;

  private AtJson(String text) {
    this.text = text;
  }

  /** Reads a JSON text. */
  public static Object parse(String text) {
    AtJson reader = new AtJson(text);
    Object value = reader.value();
    reader.space();
    if (reader.at < text.length()) {
      throw reader.unexpected();
    }
    return value;
  }

  /** Writes a value, as {@code JSON.stringify(value)}. */
  public static String write(Object value) {
    StringBuilder out = new StringBuilder();
    write(value, out);
    return out.toString();
  }

  static void write(Object value, StringBuilder out) {
    if (value instanceof String s) {
      string(s, out);
    } else if (value instanceof Number n) {
      double d = n.doubleValue();
      out.append(Double.isFinite(d) ? Js.number(d) : "null");
    } else if (value instanceof Boolean) {
      out.append(value);
    } else if (value instanceof Map<?, ?> map) {
      @SuppressWarnings("unchecked")
      Map<String, Object> object = (Map<String, Object>) map;
      out.append('{');
      boolean first = true;
      for (String key : Js.keys(object)) {
        Object item = object.get(key);
        if (item == Undefined.INSTANCE) {
          continue;
        }
        if (!first) {
          out.append(',');
        }
        first = false;
        string(key, out);
        out.append(':');
        write(item, out);
      }
      out.append('}');
    } else if (value instanceof List<?> list) {
      out.append('[');
      for (int i = 0; i < list.size(); i++) {
        if (i > 0) {
          out.append(',');
        }
        write(list.get(i), out);
      }
      out.append(']');
    } else if (value == null || value == Undefined.INSTANCE) {
      out.append("null");
    } else {
      throw new IllegalArgumentException("Not a JSON value: " + value.getClass().getName());
    }
  }

  private static final char[] HEX = "0123456789abcdef".toCharArray();

  private static void string(String s, StringBuilder out) {
    out.append('"');
    int from = 0;
    int length = s.length();
    for (int i = 0; i < length; i++) {
      char c = s.charAt(i);
      if (c >= ' ' && c != '"' && c != '\\' && (c < 0xD800 || c > 0xDFFF)) {
        continue;
      }
      if (Character.isHighSurrogate(c)
          && i + 1 < length
          && Character.isLowSurrogate(s.charAt(i + 1))) {
        i++;
        continue;
      }
      out.append(s, from, i);
      from = i + 1;
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default ->
            out.append("\\u")
                .append(HEX[c >> 12])
                .append(HEX[(c >> 8) & 15])
                .append(HEX[(c >> 4) & 15])
                .append(HEX[c & 15]);
      }
    }
    out.append(s, from, length).append('"');
  }

  private void space() {
    while (at < text.length()) {
      char c = text.charAt(at);
      if (c != ' ' && c != '\n' && c != '\r' && c != '\t') {
        return;
      }
      at++;
    }
  }

  private IllegalArgumentException unexpected() {
    return new IllegalArgumentException(
        at < text.length()
            ? "Unexpected character '" + text.charAt(at) + "' at " + at + " in JSON"
            : "Unexpected end of JSON");
  }

  private char peek() {
    space();
    if (at >= text.length()) {
      throw unexpected();
    }
    return text.charAt(at);
  }

  private Object value() {
    char c = peek();
    switch (c) {
      case '{':
        return object();
      case '[':
        return array();
      case '"':
        return string();
      case 't':
        return word("true", Boolean.TRUE);
      case 'f':
        return word("false", Boolean.FALSE);
      case 'n':
        return word("null", null);
      default:
        return number();
    }
  }

  private Object word(String word, Object value) {
    if (!text.startsWith(word, at)) {
      throw unexpected();
    }
    at += word.length();
    return value;
  }

  private void enter() {
    at++;
    if (++depth > MAX_DEPTH) {
      throw new IllegalArgumentException("JSON is nested deeper than " + MAX_DEPTH + " levels");
    }
  }

  private Map<String, Object> object() {
    enter();
    Map<String, Object> out = new LinkedHashMap<>();
    if (peek() == '}') {
      at++;
      depth--;
      return out;
    }
    while (true) {
      if (peek() != '"') {
        throw unexpected();
      }
      String key = string();
      if (peek() != ':') {
        throw unexpected();
      }
      at++;
      out.put(key, value());
      char c = peek();
      if (c != ',' && c != '}') {
        throw unexpected();
      }
      at++;
      if (c == '}') {
        depth--;
        return out;
      }
    }
  }

  private List<Object> array() {
    enter();
    List<Object> out = new ArrayList<>();
    if (peek() == ']') {
      at++;
      depth--;
      return out;
    }
    while (true) {
      out.add(value());
      char c = peek();
      if (c != ',' && c != ']') {
        throw unexpected();
      }
      at++;
      if (c == ']') {
        depth--;
        return out;
      }
    }
  }

  private String string() {
    int from = ++at;
    StringBuilder out = null;
    while (at < text.length()) {
      char c = text.charAt(at);
      if (c == '"') {
        String tail = text.substring(from, at++);
        return out == null ? tail : out.append(tail).toString();
      }
      if (c < ' ') {
        throw unexpected();
      }
      if (c == '\\') {
        out = out == null ? new StringBuilder() : out;
        out.append(text, from, at++);
        out.append(escape());
        from = at;
      } else {
        at++;
      }
    }
    throw unexpected();
  }

  private char escape() {
    if (at >= text.length()) {
      throw unexpected();
    }
    char c = text.charAt(at);
    switch (c) {
      case '"', '\\', '/' -> {}
      case 'b' -> c = '\b';
      case 'f' -> c = '\f';
      case 'n' -> c = '\n';
      case 'r' -> c = '\r';
      case 't' -> c = '\t';
      case 'u' -> {
        int code = 0;
        for (int i = 1; i <= 4; i++) {
          int digit = at + i < text.length() ? hex(text.charAt(at + i)) : -1;
          if (digit < 0) {
            throw unexpected();
          }
          code = code * 16 + digit;
        }
        at += 4;
        c = (char) code;
      }
      default -> throw unexpected();
    }
    at++;
    return c;
  }

  static int hex(char c) {
    return c < 128 ? Character.digit(c, 16) : -1;
  }

  private boolean digits() {
    int from = at;
    while (at < text.length() && text.charAt(at) >= '0' && text.charAt(at) <= '9') {
      at++;
    }
    return at > from;
  }

  private Number number() {
    int from = at;
    if (text.charAt(at) == '-') {
      at++;
    }
    int first = at;
    if (!digits() || (text.charAt(first) == '0' && at > first + 1)) {
      at = first;
      throw unexpected();
    }
    boolean whole = true;
    if (at < text.length() && text.charAt(at) == '.') {
      whole = false;
      at++;
      if (!digits()) {
        throw unexpected();
      }
    }
    if (at < text.length() && (text.charAt(at) == 'e' || text.charAt(at) == 'E')) {
      whole = false;
      at++;
      if (at < text.length() && (text.charAt(at) == '+' || text.charAt(at) == '-')) {
        at++;
      }
      if (!digits()) {
        throw unexpected();
      }
    }
    String number = text.substring(from, at);
    // (a whole number a double holds exactly stays a Long)
    return whole && at - first < 16 ? (Number) Long.valueOf(number) : Double.valueOf(number);
  }
}
