package dev.atscript.workflow;

import java.time.Duration;

/** How long states are kept when nothing else is said. */
record Expiry(Duration time) {
  Expiry {
    if (time != null && (time.isNegative() || time.isZero())) {
      throw new IllegalArgumentException("The time must be positive");
    }
  }

  long over(long expiresAt) {
    if (expiresAt != 0) {
      return Math.max(0, expiresAt);
    }
    return time == null ? 0 : System.currentTimeMillis() + time.toMillis();
  }
}
