package dev.atscript.workflow.spring;

import dev.atscript.AtJson;
import dev.atscript.workflow.WorkflowAnswer;
import dev.atscript.workflow.WorkflowCookie;
import dev.atscript.workflow.WorkflowRequest;
import dev.atscript.workflow.WorkflowTrigger;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.util.WebUtils;

/**
 * Runs workflows for clients such as {@code <AsWfForm>} of {@code @atscript/vue-wf}:
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/api/workflows")
 * class WorkflowsController extends AtWorkflowController {
 *   WorkflowsController() {
 *     super("users/invite", "orders/new");
 *   }
 * }
 * }</pre>
 *
 * <p>Only the workflows it names can be started or gone on with there. Who may ask at all, the security of
 * the app decides; who may do a step, the step does.
 */
public abstract class AtWorkflowController implements SmartInitializingSingleton {
  private final String[] flows;
  private WorkflowSupport support;
  private WorkflowTrigger trigger;

  /** @param flows the ids of the workflows */
  protected AtWorkflowController(String... flows) {
    if (flows.length == 0) {
      throw new IllegalArgumentException(getClass().getSimpleName() + " names no workflows");
    }
    this.flows = flows.clone();
  }

  @Autowired
  void support(WorkflowSupport support) {
    this.support = support;
  }

  /**
   * Changes what the requests are answered with. The workflows, the beans that keep states and those that
   * are an {@link dev.atscript.workflow.Outlet} are there already.
   */
  protected void configure(WorkflowTrigger.Builder trigger) {}

  @Override
  public final void afterSingletonsInstantiated() {
    WorkflowTrigger.Builder builder = support.trigger().allow(flows);
    configure(builder);
    trigger = builder.build();
  }

  /** (JSON only: a form of another site can send anything else) */
  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> run(
      HttpServletRequest request, @RequestBody(required = false) byte[] body) {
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
              .sameSite(cookie.sameSite());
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

  /**
   * Starts a workflow that someone else goes on with here, and gives the token for the link to it.
   *
   * @see WorkflowTrigger#mint
   */
  public WorkflowTrigger.Minted mint(String flow, Object context, Duration time) {
    return trigger.mint(flow, context, time);
  }
}
