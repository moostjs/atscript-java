package dev.atscript.auth;

/**
 * What a client gets for a session. The times are in milliseconds since 1970.
 *
 * @param refresh the token to get the next ones with, or null without one: then {@code refreshExpiresAt}
 *     is 0
 */
public record Tokens(
    String userId, String access, long accessExpiresAt, String refresh, long refreshExpiresAt) {
  /** (without the tokens) */
  @Override
  public String toString() {
    return "Tokens[" + userId + "]";
  }
}
