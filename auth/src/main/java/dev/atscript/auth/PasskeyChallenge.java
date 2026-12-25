package dev.atscript.auth;

import java.io.Serializable;
import java.util.Map;

/**
 * The server's half of a request for a passkey. Keep it on the server until the answer comes, as in the
 * session: never take it back from the browser as something it can read and change.
 *
 * @param value 32 random bytes in base64url
 * @param purpose an answer to one is not good for the other
 * @param userId who it was made for; null for signing in as whoever it is
 * @param inviteNonce the mark of the link of a user who is still invited, empty without one; null for
 *     others
 * @param expiresAt in milliseconds since 1970
 */
public record PasskeyChallenge(
    String value, Purpose purpose, String userId, String inviteNonce, long expiresAt) implements Serializable {
  /** What a passkey is asked for. */
  public enum Purpose {
    ADD,
    LOGIN
  }

  /** As plain values, for a store of the app. */
  public Map<String, Object> toMap() {
    Map<String, Object> out = Values.of("value", value, "purpose", purpose.name(), "expiresAt", expiresAt);
    if (userId != null) {
      out.put("userId", userId);
    }
    if (inviteNonce != null) {
      out.put("inviteNonce", inviteNonce);
    }
    return out;
  }

  /** @param map what {@link #toMap} made, or null */
  public static PasskeyChallenge of(Map<String, Object> map) {
    return map == null
        ? null
        : new PasskeyChallenge(
            (String) map.get("value"),
            Purpose.valueOf((String) map.get("purpose")),
            (String) map.get("userId"),
            (String) map.get("inviteNonce"),
            Values.number(map.get("expiresAt")));
  }

  @Override
  public String toString() {
    return "PasskeyChallenge[" + purpose + "]";
  }
}
