package dev.atscript.workflow;

import java.time.Duration;

/**
 * A cookie of an answer.
 *
 * @param maxAge how long the browser keeps it; null until it is closed, zero to remove it
 * @param sameSite {@code Strict}, {@code Lax} or {@code None}
 */
public record WorkflowCookie(
    String name,
    String value,
    Duration maxAge,
    String path,
    boolean httpOnly,
    boolean secure,
    String sameSite) {
  /** One that scripts cannot read and other sites do not send. */
  public static WorkflowCookie of(String name, String value, Duration maxAge) {
    return new WorkflowCookie(name, value, maxAge, "/", true, false, "Strict");
  }
}
