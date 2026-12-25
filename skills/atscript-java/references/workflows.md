# workflows (forms in several steps)

A workflow stops when it needs something from a person and goes on with the next request, minutes or days later. Each step is a method, each form a model. Starter: `atscript-workflow-spring-boot-starter` (the auth starter brings it).

```properties
# openssl rand -hex 32, the same on all servers
atscript.workflow.secret=${WORKFLOW_SECRET}
atscript.workflow.expires-after=30m
```

```java
@AtWorkflows("leave")
class LeaveRequests {
  static class Request { String employee; long days; String manager; boolean sent; boolean approved; }

  private final Rows<Leave> leaves;

  LeaveRequests(Database database) { leaves = Rows.of(Leave.TYPE, database); }

  @AtFlow("ask")
  Flow<Request> ask() {
    return Flow.of(Request.class).step("form").step("send").step("decide").step("save");
  }

  @AtStep("form")
  void form(Request request, @StepInput LeaveForm form) {      // done when the form came without errors
    request.employee = SecurityContextHolder.getContext().getAuthentication().getName();
    request.days = form.days();
    request.manager = form.manager();
  }

  @AtStep(value = "send", expiresIn = "7d")
  Pause send(Request request, StepRun<Request> run) {
    if (request.sent) return null;                             // the request from the link comes here again
    request.sent = true;
    run.keepIn("states");
    return Pause.email(request.manager, "leave", Map.of("employee", request.employee));
  }

  @AtStep(value = "decide", expiresIn = "7d")                  // renewToken starts the time again
  void decide(Request request, StepRun<Request> run) {
    run.renewToken();                                          // a copy of the link is worth nothing now
    request.approved = run.input(DecisionForm.class).answer() == DecisionForm.Answer.YES;
  }

  @AtStep("save")
  @Transactional
  public void save(Request request, StepRun<Request> run) {
    leaves.insert(Map.of("employee", request.employee, "days", request.days, "approved", request.approved));
    run.finish(Finish.done().message(Finish.Level.SUCCESS, "Thank you").go(Go.to("/leave")));
  }
}

@RestController
@RequestMapping("/api/leave")
class LeaveController extends AtWorkflowController {
  LeaveController() { super("leave/ask"); }                    // only the workflows it names
}

@Bean
HeldStates states(Database database) {                         // the name of the bean is what keepIn takes
  return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofDays(1));
}

@Bean
Outlet email(JavaMailSender sender) {                          // what Pause.email sends
  return Outlet.email(mail -> send(sender, mail.target(), "https://hr.example/decide?wfs=" + mail.token()));
}
```

`WorkflowState` is a table of your own that extends `AsWfStateRecord` from `@atscript/java/workflow-states`: [users.md](users.md#models). In the browser: `<AsWfForm path="/api/leave" name="leave/ask" :types="types" />`, on the page of a link with `token-transport="query"`.

## Parts

| | |
| --- | --- |
| `Flow` | `step(name)`, `step(name, condition)`, `when(condition, steps)`, `loop(condition, steps)`, `breakIf`, `continueIf`. `"/shared/thanks"` is a step of another class |
| wrong input only the server knows | `throw run.ask(GuestForm.class).error("email", "Known already")` |
| buttons beside Submit (`@ui.form.action`, `@wf.action.withData`) | take `@StepInput FormInput<CodeForm> form`: `action()`, `value()`, `values()` |
| `Finish` | `done()`, `with(data)`, `aborted(reason)`, then `message`, `go`, `goAfter`, `choose`, `cookie` |
| a link without a request | `controller.mint("users/invite", context, Duration.ofDays(7)).token()` |
| settings of a controller | override `configure(WorkflowTrigger.Builder)`: `resumeOnly`, `startOnly`, `block`, `beforeResume`, `restoreAfter`, `context`, `tokenCookie` |

## Rules

| # | Rule |
| --- | --- |
| 1 | **A workflow begins in a sealed token in the browser, which can be sent again and again.** Before a step that pays, stores, lets someone in or sends a link: `run.keepIn("<bean>")`. A token of a table is good once. |
| 2 | The security of the app decides who reaches the endpoint, and nothing else: with a link another person goes on. A step that needs a right checks it itself; `beforeResume` refuses without using the link up. |
| 3 | With `@StepInput` the form is asked for before `@PreAuthorize` and before the method: check the right in a step before it. |
| 4 | A step that returns a `Pause` is called again by the next request: note in the context that it was done. |
| 5 | A step that returns goes on to the next at once. Only a missing form or a `Pause` stops. |
| 6 | `throw` the pause: a `@Transactional` step is undone. `return` it: what was written stays. **Count wrong passwords and codes with `return`**, and in a table per account: a count in the context starts at 0 with each new workflow. |
| 7 | The context is kept as JSON: a class with plain fields, a generated record or a `Map`; no beans. In a table it is plain text: no passwords or codes, only hashes. |
| 8 | The client gets nothing of the context but what the form names with `@wf.context.pass`. Never name a secret there. To set such a value before the form is shown, use `run.input(X.class)` in the method instead of `@StepInput`. |
| 9 | Call `run.renewToken()` in the step a link opens, and in each step that takes a code or password. The time starts again then: `expiresIn` of that step, else the default of the bean. |
| 10 | A step is not private; with `@Transactional` or `@PreAuthorize` not final either, and `public` is safest. It takes the context, one `@StepInput`, a `StepRun`, and nothing else; it returns nothing or a `Pause`. |
| 11 | After a new version with other steps in the same places waiting workflows end with 410. Add steps at the end, or make a workflow with a new id. |
| 12 | A used token of a table is gone when a step throws. `restoreAfter(which, times)` makes it good again: the step must bear to run twice. |
| 13 | Without the secret, the only `HeldStates` bean keeps all workflows from the start. With several, `mint` throws unless its fourth argument names one. |
| 14 | `tokenCookie` needs stored states: browsers drop cookies over 4 KB. |
| 15 | Expired states stay in the table: `tableStates.removeOver(Duration.ofDays(7))` in a nightly job. |
| 16 | `@wf.*` needs the plugin `@atscript/moost-wf/plugin` in the config, `@ui.form.fn.*` the one of `@atscript/ui-fns/plugin`. |
| 17 | Starting a workflow costs nothing: limit how many emails a client can cause, and answer an unknown address as a known one. |
| 18 | Spring Security without the auth starter refuses every request of a form: [CSRF](roles.md#csrf). |

Refusals: 400 `WF_MISSING`, 403 `WF_FORBIDDEN` (not one of this controller), 404 `WF_NOT_FOUND`, 410 `WF_EXPIRED` or `WF_INVALID_TOKEN`.

See also: https://java.atscript.dev/workflows/ , https://java.atscript.dev/workflows/example (the whole example), https://java.atscript.dev/workflows/states ; the browser side: skill `moostjs/atscript-ui`
