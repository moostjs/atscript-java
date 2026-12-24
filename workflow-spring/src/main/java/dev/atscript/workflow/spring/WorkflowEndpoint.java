package dev.atscript.workflow.spring;

import dev.atscript.AtJson;
import dev.atscript.workflow.WorkflowAnswer;
import dev.atscript.workflow.WorkflowCookie;
import dev.atscript.workflow.WorkflowRequest;
import dev.atscript.workflow.WorkflowTrigger;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.WebUtils;

/**
 * Answers the requests of one endpoint for workflows. For a controller that is no {@link
 * AtWorkflowController}, as it has several of them: {@link WorkflowSupport#endpoint}.
 */
public final class WorkflowEndpoint {
  private final WorkflowTrigger trigger;

  WorkflowEndpoint(WorkflowTrigger trigger) {
    this.trigger = trigger;
  }

  WorkflowTrigger trigger() {
    return trigger;
  }

  /** @param body of a request with JSON: do not take another, which a form of another site could send */
  public ResponseEntity<byte[]> answer(HttpServletRequest request, byte[] body) {
    WorkflowAnswer answer =
        trigger.handle(
            new WorkflowRequest(
                body(body),
                request::getParameter,
                name -> {
                  Cookie cookie = WebUtils.getCookie(request, name);
                  return cookie == null ? null : cookie.getValue();
                }));
    ResponseEntity.BodyBuilder out =
        ResponseEntity.status(HttpStatus.CREATED)
            .contentType(MediaType.APPLICATION_JSON)
            .header(HttpHeaders.CACHE_CONTROL, "no-store");
    for (WorkflowCookie cookie : answer.cookies()) {
      ResponseCookie.ResponseCookieBuilder set =
          ResponseCookie.from(cookie.name(), cookie.value())
              .path(cookie.path())
              .httpOnly(cookie.httpOnly())
              .secure(cookie.secure())
              .sameSite(cookie.sameSite())
              .domain(cookie.domain());
      if (cookie.maxAge() != null) {
        set.maxAge(cookie.maxAge());
      }
      out.header(HttpHeaders.SET_COOKIE, set.build().toString());
    }
    return out.body(AtJson.write(answer.body()).getBytes(StandardCharsets.UTF_8));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> body(byte[] body) {
    try {
      return body != null
              && AtJson.parse(new String(body, StandardCharsets.UTF_8)) instanceof Map<?, ?> map
          ? (Map<String, Object>) map
          : null;
    } catch (IllegalArgumentException e) {
      // (it has no token and names no workflow: that is what is wrong with it)
      return null;
    }
  }
}
