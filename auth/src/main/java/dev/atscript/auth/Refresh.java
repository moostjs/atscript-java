package dev.atscript.auth;

import java.time.Duration;

/**
 * How sessions go on when their access token is over.
 *
 * @param time how long a refresh token is good
 * @param rotation what becomes of it when it is used
 * @param grace how long a used one gives the same tokens again: two tabs may ask at the same time, or an
 *     answer may be lost. After that it counts as stolen
 * @param endAll whether a stolen one ends all sessions of the user, not only its own
 */
public record Refresh(Duration time, Rotation rotation, Duration grace, boolean endAll) {
  public enum Rotation {
    /** A new one each time, and with it the time begins again: a session lasts as long as it is used. */
    SLIDING,
    /** A new one each time, for the rest of the time: a session has a fixed end. */
    ALWAYS,
    /** The same one until it is over. Nobody notices a copy. */
    NONE
  }

  public Refresh {
    if (time.isZero() || time.isNegative() || grace.isNegative()) {
      throw new IllegalArgumentException("A refresh token needs time to be good, and no negative grace");
    }
  }

  /** Rotation with sliding time and 30 seconds of grace. */
  public static Refresh sliding(Duration time) {
    return new Refresh(time, Rotation.SLIDING, Duration.ofSeconds(30), false);
  }

  /** Rotation with a fixed end and 30 seconds of grace. */
  public static Refresh fixed(Duration time) {
    return new Refresh(time, Rotation.ALWAYS, Duration.ofSeconds(30), false);
  }
}
