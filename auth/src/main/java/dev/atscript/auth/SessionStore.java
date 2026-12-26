package dev.atscript.auth;

import java.util.List;

/**
 * Where the tokens of sessions are kept. What is over may be left out, and removed, at any time.
 *
 * <p>The keys say nothing of the tokens: they are hashes, unless {@link Sessions.Builder#keys} says
 * otherwise.
 */
public interface SessionStore {
  /** A stored token with its key. */
  record Kept(String key, Credential credential) {}

  void put(String key, Credential credential);

  /** Null where there is none, or none any more. */
  Credential get(String key);

  /**
   * Notes what a refresh token was exchanged for. Of several requests with the same token only the first
   * one may do so.
   *
   * @param credential with its {@link Credential#rotatedAt}
   * @return false when it was noted before, or the token is gone
   */
  boolean rotate(String key, Credential credential);

  /** Notes when a token was used, if it is still there. */
  void touch(String key, long at);

  void remove(String key);

  /** Removes all of a user. */
  void removeAll(String userId);

  List<Kept> of(String userId);

  /** What is to be removed when sessions of a user end: more than {@link #of}, if there is more. */
  default List<Kept> toEnd(String userId) {
    return of(userId);
  }
}
