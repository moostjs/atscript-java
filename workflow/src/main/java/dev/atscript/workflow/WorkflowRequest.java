package dev.atscript.workflow;

import java.util.Map;
import java.util.function.UnaryOperator;

/**
 * What a client asks of a {@link WorkflowTrigger}.
 *
 * @param body the JSON of the request, or null
 * @param query the value of a parameter of the address, or null
 * @param cookie the value of a cookie, or null
 */
public record WorkflowRequest(
    Map<String, Object> body, UnaryOperator<String> query, UnaryOperator<String> cookie) {
  /** (without what is in it: there may be tokens and passwords) */
  @Override
  public String toString() {
    return "WorkflowRequest";
  }

  public static WorkflowRequest of(Map<String, Object> body) {
    return new WorkflowRequest(body, name -> null, name -> null);
  }
}
