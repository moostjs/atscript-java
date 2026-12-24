package dev.atscript.auth;

import java.time.Duration;

/**
 * When wrong passwords and codes lock an account.
 *
 * @param attempts how many of them; 0 for never
 * @param time how long, or {@link Duration#ZERO} until someone unlocks it
 */
public record Lockout(int attempts, Duration time) {
  /** After 10 for 15 minutes. */
  public static final Lockout DEFAULT = new Lockout(10, Duration.ofMinutes(15));

  /** Never: then something else has to limit how often passwords can be tried. */
  public static final Lockout NONE = new Lockout(0, Duration.ZERO);

  public Lockout {
    if (attempts < 0 || time.isNegative()) {
      throw new IllegalArgumentException("No lockout: " + attempts + " attempts, " + time);
    }
  }
}
