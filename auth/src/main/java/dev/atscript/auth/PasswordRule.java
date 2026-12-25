package dev.atscript.auth;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.IntPredicate;
import java.util.function.Predicate;

/** What a new password must be like. The form checks the rules it can as well, while the user types. */
public final class PasswordRule {
  private final String code;
  private final String description;
  private final String message;
  private final Map<String, Object> params;
  private final Predicate<String> check;
  private final String script;

  private PasswordRule(
      String code,
      String description,
      String message,
      Map<String, Object> params,
      Predicate<String> check,
      String script) {
    this.code = code;
    this.description = description;
    this.message = message;
    this.params = params;
    this.check = check;
    this.script = script;
  }

  /**
   * A rule of the app, checked on the server.
   *
   * @param description what the form lists: {@code "Not the name of the company"}
   * @param message what someone is told whose password is not like that; null for the description
   */
  public static PasswordRule of(String description, String message, Predicate<String> check) {
    return new PasswordRule(
        null, description, message == null || message.isEmpty() ? description : message, Map.of(), check, null);
  }

  /**
   * This rule for the form as well.
   *
   * @param script the same check as a function in JavaScript that uses nothing but its parameter:
   *     {@code (v) => !v.includes("acme")}
   */
  public PasswordRule script(String script) {
    return new PasswordRule(code, description, message, params, check, script);
  }

  public static PasswordRule minLength(int min) {
    return new PasswordRule(
        "PP_MIN_LENGTH",
        "Minimum length " + min,
        "Password must be at least " + min + " characters long",
        Map.of("min", min),
        password -> password.length() >= min,
        "(v) => ((v, min) => v.length >= min)(v, " + min + ")");
  }

  /** @param count how many of A to Z */
  public static PasswordRule upperCase(int count) {
    return counting(count, "PP_UPPERCASE", "uppercase character", "[A-Z]", c -> c >= 'A' && c <= 'Z');
  }

  /** @param count how many of a to z */
  public static PasswordRule lowerCase(int count) {
    return counting(count, "PP_LOWERCASE", "lowercase character", "[a-z]", c -> c >= 'a' && c <= 'z');
  }

  public static PasswordRule digits(int count) {
    return counting(count, "PP_NUMBER", "number", "\\d", c -> c >= '0' && c <= '9');
  }

  /** @param count how many characters other than A to Z, a to z and digits */
  public static PasswordRule specialCharacters(int count) {
    return counting(
        count,
        "PP_SPECIAL_CHAR",
        "special character",
        "[^A-Za-z0-9]",
        c -> !(c >= 'A' && c <= 'Z' || c >= 'a' && c <= 'z' || c >= '0' && c <= '9'));
  }

  private static PasswordRule counting(
      int count, String code, String what, String pattern, IntPredicate counts) {
    String many = count + " " + what + (count == 1 ? "" : "s");
    return new PasswordRule(
        code,
        "At least " + many,
        "Password must include at least " + many,
        Map.of("count", count),
        password -> password.chars().filter(counts).count() >= count,
        "(v) => ((v, n) => (v.match(/" + pattern + "/g) || []).length >= n)(v, " + count + ")");
  }

  /** @param max how many times the same character may follow itself */
  public static PasswordRule maxRepeated(int max) {
    return new PasswordRule(
        "PP_MAX_REPEATED",
        "No more than " + max + " consecutive repeated characters",
        "Password must not have more than " + max + " consecutive repeated characters",
        Map.of("max", max),
        password -> !repeats(password, max),
        "(v) => ((v, maxRepeated) => !new RegExp(`(.)\\\\1{${maxRepeated},}`).test(v))(v, " + max + ")");
  }

  /** As {@code /(.)\1{max,}/} of JavaScript, which counts UTF-16 units and leaves line ends out. */
  private static boolean repeats(String password, int max) {
    int run = 0;
    for (int i = 0; i < password.length(); i++) {
      char c = password.charAt(i);
      if (c == '\n' || c == '\r' || c == '\u2028' || c == '\u2029') {
        run = 0;
        continue;
      }
      run = i > 0 && run > 0 && password.charAt(i - 1) == c ? run + 1 : 1;
      if (run > max) {
        return true;
      }
    }
    return false;
  }

  boolean allows(String password) {
    return check.test(password);
  }

  String message() {
    return message;
  }

  /** How it went, for the details of an error: {@code {description, passed, errorMessage, code?, params?}}. */
  Map<String, Object> told(boolean passed) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("description", description);
    out.put("passed", passed);
    out.put("errorMessage", message);
    named(out);
    return out;
  }

  /** What the form gets, or null for a rule only the server checks. */
  Map<String, Object> sent() {
    if (script == null) {
      return null;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("rule", script);
    out.put("description", description);
    out.put("errorMessage", message);
    named(out);
    return out;
  }

  private void named(Map<String, Object> out) {
    if (code != null) {
      out.put("code", code);
      out.put("params", params);
    }
  }
}
