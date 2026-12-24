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
  /** One that scripts cannot read, other sites do not send, and only HTTPS carries. */
  public static WorkflowCookie of(String name, String value, Duration maxAge) {
    return new WorkflowCookie(name, value, maxAge, "/", true, true, "Strict");
  }

  /** This one for plain HTTP as well, as for a server on another computer while it is developed. */
  public WorkflowCookie withoutHttps() {
    return new WorkflowCookie(name, value, maxAge, path, httpOnly, false, sameSite);
  }

  /** (without the value: it may be a session) */
  @Override
  public String toString() {
    return "WorkflowCookie[name=" + name + "]";
  }
}
