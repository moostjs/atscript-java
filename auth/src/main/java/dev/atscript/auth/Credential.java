package dev.atscript.auth;

import java.util.Map;

/**
 * A token as a {@link SessionStore} keeps it. The times are in milliseconds since 1970, 0 for none.
 *
 * @param refresh whether it is a refresh token, not an access token
 * @param parent the hash of the refresh token it was made with, or null
 * @param rotatedAt when a refresh token was used
 * @param next what it was exchanged for then, or null
 * @param metadata may be empty
 * @param data the fields of the app
 */
public record Credential(
    String userId,
    boolean refresh,
    long issuedAt,
    long expiresAt,
    String sessionId,
    String parent,
    long rotatedAt,
    Tokens next,
    long lastSeenAt,
    Map<String, Object> metadata,
    Map<String, Object> data) {
  Credential rotated(long at, Tokens next) {
    return new Credential(
        userId, refresh, issuedAt, expiresAt, sessionId, parent, at, next, lastSeenAt, metadata, data);
  }

  Credential about(Map<String, Object> metadata) {
    return new Credential(
        userId, refresh, issuedAt, expiresAt, sessionId, parent, rotatedAt, next, lastSeenAt, metadata, data);
  }

  Credential seen(long at) {
    return new Credential(
        userId, refresh, issuedAt, expiresAt, sessionId, parent, rotatedAt, next, at, metadata, data);
  }

  @Override
  public String toString() {
    return "Credential[" + userId + "]";
  }
}
