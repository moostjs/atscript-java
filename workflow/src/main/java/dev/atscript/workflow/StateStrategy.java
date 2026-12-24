package dev.atscript.workflow;

/**
 * Where a workflow that waits is kept: {@link SealedStates in the token itself}, or {@link HeldStates
 * in a store}.
 */
public interface StateStrategy {
  /**
   * A state and when it is over.
   *
   * @param expiresAt in milliseconds; 0 for never
   */
  record Kept(StoredState state, long expiresAt) {}

  /**
   * Keeps a state and gives the token for it.
   *
   * @param expiresAt in milliseconds; 0 for the default of the strategy, -1 for never
   * @param token the token to keep it under, where the strategy can; or null for a new one
   */
  String keep(StoredState state, long expiresAt, String token);

  /** Whether a token is used up when its state is {@link #take taken}. */
  boolean once();

  /** When a state that is kept now is over, for the same {@code expiresAt}; 0 for never. */
  long over(long expiresAt);

  /** The state of a token, or null for one that is unknown or over. */
  Kept look(String token);

  /**
   * {@link #look}, and the token is used up, where the strategy can do that. Of several requests at
   * once only one gets the state.
   */
  Kept take(String token);
}
