package dev.atscript.mcp.spring;

import org.springframework.web.method.HandlerMethod;

/** Decides whether the user of the request may call a tool. */
interface ToolAccess {
  /**
   * Refuses the call by an exception.
   *
   * @return what the user may do, for a parameter of that type; null when nothing decides about the tool
   */
  Object require(HandlerMethod method);

  /** Whether the method can have a parameter of this type. */
  boolean gives(Class<?> parameter);
}
