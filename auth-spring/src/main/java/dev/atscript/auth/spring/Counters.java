package dev.atscript.auth.spring;

import java.time.Duration;

/**
 * Counts what must not happen too often, as wrong codes. By default each server counts for itself; an app
 * on several servers has a bean of this type that counts for all, as with Redis.
 */
public interface Counters {
  /**
   * Counts one more.
   *
   * @param time how long it is counted, from the first one
   * @return how many there are now. Of several at once no two get the same number
   */
  long hit(String key, Duration time);

  /** How many there are; 0 when the time is over. */
  long count(String key);

  /** Has what is counted already stay for this time from now. */
  void keep(String key, Duration time);

  /** Starts again at 0. */
  void reset(String key);
}
