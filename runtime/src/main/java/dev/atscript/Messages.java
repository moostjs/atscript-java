package dev.atscript;

import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.StringJoiner;

/** The validator's error codes and their default English templates. */
public final class Messages {
  private static final Map<String, String> TEMPLATES = new LinkedHashMap<>();
  private static final Map<String, String> FORMAT_CODES = new HashMap<>();

  static {
    TEMPLATES.put("REQUIRED", "Must not be empty");
    TEMPLATES.put("REQUIRED_CHECKED", "Must be checked");
    TEMPLATES.put("TYPE", "Expected {expected}, got {actual}");
    TEMPLATES.put("TYPE_ARRAY", "Expected array");
    TEMPLATES.put("TYPE_OBJECT", "Expected object");
    TEMPLATES.put("TYPE_DECIMAL", "Expected string (decimal), got {actual}");
    TEMPLATES.put("TYPE_LONG", "Expected string (long), got {actual}");
    TEMPLATES.put("NOT_FINITE", "Expected finite number, got {actual}");
    TEMPLATES.put("DECIMAL_FORMAT", "Invalid decimal format: \"{value}\"");
    TEMPLATES.put(
        "LONG_FORMAT",
        "Invalid long: \"{value}\" (an integer from -9223372036854775808 to 9223372036854775807, "
            + "no \"+\" or leading zeros)");
    TEMPLATES.put("NEVER", "No value is allowed here");
    TEMPLATES.put("LITERAL", "Expected {expected}, got {actual}");
    TEMPLATES.put("UNION", "Value does not match any of the allowed types: {expected}");
    TEMPLATES.put("UNION_DISCRIMINATOR", "Expected one of {allowed}, got {actual}");
    TEMPLATES.put("UNEXPECTED_PROPERTY", "Unexpected property");
    TEMPLATES.put("TUPLE_LENGTH", "Expected array of length {length}");
    TEMPLATES.put(
        "MIN_LENGTH", "Expected minimum length of {min} characters, got {actual} characters");
    TEMPLATES.put(
        "MAX_LENGTH", "Expected maximum length of {max} characters, got {actual} characters");
    TEMPLATES.put("MIN_ITEMS", "Expected minimum length of {min} items, got {actual} items");
    TEMPLATES.put("MAX_ITEMS", "Expected maximum length of {max} items, got {actual} items");
    TEMPLATES.put("UNIQUE_ITEMS", "Duplicate items are not allowed");
    TEMPLATES.put("MIN_KEYS", "Expected at least {min} properties, got {actual}");
    TEMPLATES.put("MAX_KEYS", "Expected at most {max} properties, got {actual}");
    TEMPLATES.put("PATTERN", "Value is expected to match pattern \"{pattern}\"");
    TEMPLATES.put("INT", "Expected integer, got {actual}");
    TEMPLATES.put("MIN", "Expected minimum {min}, got {actual}");
    TEMPLATES.put("MAX", "Expected maximum {max}, got {actual}");
    TEMPLATES.put("EXCLUSIVE_MIN", "Expected greater than {min}, got {actual}");
    TEMPLATES.put("EXCLUSIVE_MAX", "Expected less than {max}, got {actual}");
    format("EMAIL", "Invalid email format.");
    format("PHONE", "Invalid phone number format.");
    format("DATE", "Invalid date format.");
    format("DAY", "Expected a real day such as 2026-12-31.");
    format("ISO_DATE", "Invalid ISO date format.");
    format("UUID", "Invalid UUID format.");
    format("URL", "Invalid URL format.");
    format("IPV4", "Invalid IPv4 address.");
    format("IPV6", "Invalid IPv6 address.");
    format("IP", "Invalid IP address.");
  }

  private Messages() {}

  private static void format(String code, String text) {
    TEMPLATES.put(code, text);
    FORMAT_CODES.put(text, code);
  }

  /** The default templates of the built-in codes. */
  public static Map<String, String> templates() {
    return Collections.unmodifiableMap(TEMPLATES);
  }

  /** The default template of a built-in code, or null. */
  public static String template(String code) {
    return TEMPLATES.get(code);
  }

  /** The code of a primitive's own format message ({@code string.email}), or null. */
  public static String formatCode(String message) {
    return message == null ? null : FORMAT_CODES.get(message);
  }

  /** Fills the <code>{name}</code> placeholders of a template; one without a param stays. */
  public static String format(String template, Map<String, Object> params) {
    int open = template.indexOf('{');
    if (open < 0) {
      return template;
    }
    StringBuilder out = new StringBuilder();
    int from = 0;
    while (open >= 0) {
      int end = open + 1;
      while (end < template.length() && isWord(template.charAt(end))) {
        end++;
      }
      if (end > open + 1 && end < template.length() && template.charAt(end) == '}') {
        String name = template.substring(open + 1, end);
        if (params.containsKey(name)) {
          out.append(template, from, open).append(text(params.get(name)));
          from = end + 1;
        }
      }
      open = template.indexOf('{', end);
    }
    return out.append(template, from, template.length()).toString();
  }

  private static boolean isWord(char c) {
    return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
  }

  private static String text(Object value) {
    if (value instanceof List<?> list) {
      StringJoiner out = new StringJoiner(", ");
      list.forEach(item -> out.add(Js.string(item)));
      return out.toString();
    }
    return Js.string(value);
  }
}
