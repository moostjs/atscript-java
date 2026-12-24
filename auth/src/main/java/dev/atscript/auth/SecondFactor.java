package dev.atscript.auth;

import java.util.Map;

/**
 * A second factor of a user.
 *
 * @param name {@code totp} for an authenticator app, {@code email} or {@code sms}
 * @param confirmed whether the user has shown that it works; others are not asked for
 * @param value the secret of the authenticator app, the address or the number
 */
public record SecondFactor(String name, boolean confirmed, String value) {
  public static final String TOTP = "totp";
  public static final String EMAIL = "email";
  public static final String SMS = "sms";

  static SecondFactor of(Map<String, Object> map) {
    return new SecondFactor(
        (String) map.get("name"), Values.is(map.get("confirmed")), (String) map.get("value"));
  }

  Map<String, Object> toMap() {
    return Values.of("name", name, "confirmed", confirmed, "value", value);
  }

  /** The address or number with most of it hidden, as {@code a***n@example.com}; empty for an app. */
  public String masked() {
    if (value == null) {
      return "";
    }
    int at = name.equals(EMAIL) ? value.indexOf('@') : -1;
    return switch (name) {
      case EMAIL -> at < 0 ? mask(value) : mask(value.substring(0, at)) + value.substring(at);
      case SMS -> mask(value);
      default -> "";
    };
  }

  private static String mask(String text) {
    if (text.isEmpty()) {
      return "";
    }
    if (text.length() <= 2) {
      return "***";
    }
    int shown = Math.max(1, text.length() / 4);
    return text.substring(0, shown) + "***" + text.substring(text.length() - shown);
  }

  @Override
  public String toString() {
    return "SecondFactor[" + name + "]";
  }
}
