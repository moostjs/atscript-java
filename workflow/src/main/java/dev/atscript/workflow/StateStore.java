package dev.atscript.workflow;

/**
 * Where {@link HeldStates} keeps the states of workflows. The keys it is given are made from tokens,
 * and tokens cannot be told from them.
 */
public interface StateStore {
  /**
   * Stores a state, in the place of the one that is there.
   *
   * @param expiresAt in milliseconds; 0 for never
   */
  void put(String key, StoredState state, long expiresAt);

  /** The state, or null; one that is over may be given. */
  StateStrategy.Kept get(String key);

  /** Takes the state out. Of several that ask at once only one gets it, the others null. */
  StateStrategy.Kept remove(String key);
}
