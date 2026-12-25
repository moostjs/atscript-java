package dev.atscript.workflow.spring;

import dev.atscript.workflow.WorkflowTrigger;
import jakarta.servlet.http.HttpServletRequest;
import java.time.Duration;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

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
  private WorkflowEndpoint endpoint;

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
    endpoint = support.endpoint(this::configure, flows);
  }

  /** (JSON only: a form of another site can send anything else) */
  @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> run(
      HttpServletRequest request, @RequestBody(required = false) byte[] body) {
    return endpoint.answer(request, body);
  }

  /**
   * Starts a workflow that someone else goes on with here, and gives the token for the link to it.
   *
   * @see WorkflowTrigger#mint
   */
  public WorkflowTrigger.Minted mint(String flow, Object context, Duration time) {
    return endpoint.trigger().mint(flow, context, time);
  }

  /**
   * The same where several strategies store states.
   *
   * @param strategy the name of the bean the workflow starts in
   */
  public WorkflowTrigger.Minted mint(String flow, Object context, Duration time, String strategy) {
    return endpoint.trigger().mint(flow, context, time, strategy);
  }
}
