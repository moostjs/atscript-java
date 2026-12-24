package dev.atscript.workflow;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * Keeps states in a {@link StateStore}; the client has a random token. A token works once: with the
 * request that uses it the state is taken out, and put back under the same token when the workflow
 * waits again.
 *
 * <p>The store does not get the tokens, but hashes of them: who can read it can use none.
 */
public final class HeldStates implements StateStrategy {
  private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();

  private final SecureRandom random = new SecureRandom();
  private final StateStore store;
  private final Expiry expiry;

  /** @param time how long a workflow waits, or null for ever */
  public HeldStates(StateStore store, Duration time) {
    this.store = store;
    this.expiry = new Expiry(time);
  }

  /** (as the TypeScript library makes it with {@code hashHandles}) */
  private static String key(String token) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return "wfh1_" + ENCODER.encodeToString(hash);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  @Override
  public String keep(StoredState state, long expiresAt, String token) {
    String out = token;
    if (out == null) {
      byte[] bytes = new byte[16];
      random.nextBytes(bytes);
      out = ENCODER.encodeToString(bytes);
    }
    store.put(key(out), state, over(expiresAt));
    return out;
  }

  @Override
  public boolean once() {
    return true;
  }

  @Override
  public long over(long expiresAt) {
    return expiry.over(expiresAt);
  }

  @Override
  public Kept look(String token) {
    return good(store.get(key(token)));
  }

  @Override
  public Kept take(String token) {
    return good(store.remove(key(token)));
  }

  private static Kept good(Kept kept) {
    return kept == null || kept.expiresAt() > 0 && System.currentTimeMillis() > kept.expiresAt()
        ? null
        : kept;
  }
}
