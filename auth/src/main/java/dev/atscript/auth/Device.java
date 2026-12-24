package dev.atscript.auth;

import java.util.Map;

/**
 * A browser of a user, known by the token in its cookie.
 *
 * @param ip the address it is bound to, or null
 * @param issuedAt in milliseconds since 1970, as {@code expiresAt}
 * @param name what the user knows it by, or null
 */
public record Device(String token, String ip, long issuedAt, long expiresAt, String name) {
  static Device of(Map<String, Object> map) {
    return new Device(
        (String) map.get("token"),
        (String) map.get("ip"),
        Values.number(map.get("issuedAt")),
        Values.number(map.get("expiresAt")),
        (String) map.get("name"));
  }

  Map<String, Object> toMap() {
    Map<String, Object> out = Values.of("token", token, "issuedAt", issuedAt, "expiresAt", expiresAt);
    if (ip != null) {
      out.put("ip", ip);
    }
    if (name != null) {
      out.put("name", name);
    }
    return out;
  }

  /** (without the token) */
  @Override
  public String toString() {
    return "Device[" + name + "]";
  }
}
