package dev.atscript.spring;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.method.HandlerMethod;

/**
 * Is asked once more who a request is from and what they may do, when its body was long in coming: a client
 * can send the headers and keep the body back for minutes, and a right may be taken away meanwhile. Beans of
 * this type are asked in their order, when the whole body is in and before anything is made of it.
 *
 * <p>The starters for signing in and for roles bring theirs. An app needs one if it keeps for a request what
 * it has found out about the user before the body was read.
 */
@FunctionalInterface
public interface LateBodyCheck {
  /** Refuses the request by an exception, or has it go on with what holds now. */
  void checkAgain(HttpServletRequest request, HandlerMethod method);
}
