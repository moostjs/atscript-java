package dev.atscript.auth;

import java.util.Map;

/**
 * A passkey of a user, for a list of them. Its key is not here.
 *
 * @param id names it in {@link Passkeys#rename} and {@link Passkeys#remove}
 * @param name what the user calls it
 * @param createdAt when it was added, in milliseconds since 1970
 * @param lastUsedAt when it was used last, or 0
 * @param synced whether it is on several devices of the user, as it said when it was used last
 */
public record Passkey(String id, String name, long createdAt, long lastUsedAt, boolean synced) {
  static Passkey of(Map<String, Object> map) {
    return new Passkey(
        (String) map.get("id"),
        (String) map.get("name"),
        Values.number(map.get("createdAt")),
        Values.number(map.get("lastUsedAt")),
        Values.is(map.get("backedUp")));
  }
}
