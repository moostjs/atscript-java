---
outline: deep
description: "A complete Atscript workflow in Spring Boot: an employee asks for leave, the manager gets an email with a link and decides in a form."
---

# Example: An Approval by Email

An employee asks for leave. The manager gets an email with a link, opens a form and decides, perhaps days later. This is all of it for the server; the [overview](/workflows/) explains the parts.

It needs the setup of the overview, Spring Security with [writes allowed](/access/#let-the-tables-write), the starter `spring-boot-starter-mail`, and the table for [stored states](/workflows/states#store-states-in-a-table).

## The models

```atscript
@db.table 'leaves'
export interface Leave {
    @meta.id
    @db.default.increment
    id: number.int
    employee: string
    days: number.int
    approved: boolean
}

@meta.label 'Ask for leave'
export interface LeaveForm {
    @meta.label 'Days'
    @expect.min 1, 'At least one day'
    days: number.int

    @meta.label 'Email of your manager'
    manager: string.email
}

@meta.label 'A request for leave'
@wf.context.pass 'employee'
@wf.context.pass 'days'
export interface DecisionForm {
    @meta.label 'Your answer'
    answer: 'yes' | 'no'
}
```

`@wf.context.pass` sends the name and the days along with the second form, so that the page can show them.

## The workflow

```java
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.workflow.Finish;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.spring.AtFlow;
import dev.atscript.workflow.spring.AtStep;
import dev.atscript.workflow.spring.AtWorkflows;
import dev.atscript.workflow.spring.StepInput;

@AtWorkflows("leave")
class LeaveRequests {
  /** What the workflow knows while it waits. */
  static class Request {
    String employee;
    long days;
    String manager;
    boolean sent;
    boolean approved;
  }

  private final Rows<Leave> leaves;

  LeaveRequests(Database database) {
    leaves = Rows.of(Leave.TYPE, database);
  }

  @AtFlow("ask")
  Flow<Request> ask() {
    return Flow.of(Request.class).step("form").step("send").step("decide").step("save");
  }

  // the steps, see below
}
```

The steps:

```java
/** The employee fills in the first form. */
@AtStep("form")
void form(Request request, @StepInput LeaveForm form) {
  request.employee = SecurityContextHolder.getContext().getAuthentication().getName();
  request.days = form.days();
  request.manager = form.manager();
}

/** The manager gets a link. The next request, from that link, comes here again and goes on. */
@AtStep(value = "send", expiresIn = "7d")
Pause send(Request request, StepRun<Request> run) {
  if (request.sent) {
    return null;
  }
  request.sent = true;
  run.keepIn("table");
  return Pause.email(request.manager, "leave", Map.of("employee", request.employee));
}
```

```java
/** The manager sees the second form. */
@AtStep(value = "decide", expiresIn = "7d")
void decide(Request request, StepRun<Request> run) {
  run.renewToken();
  DecisionForm form = run.input(DecisionForm.class);
  request.approved = form.answer() == DecisionForm.Answer.YES;
}

@AtStep("save")
@Transactional
public void save(Request request, StepRun<Request> run) {
  leaves.insert(Map.of(
      "employee", request.employee, "days", request.days, "approved", request.approved));
  run.finish(Finish.done().message(Finish.Level.SUCCESS, "Thank you, your answer is stored."));
}
```

- `send` is called twice: it sends the email and pauses, and the request from the link goes on after it.
- `keepIn("table")` has the request wait in the database, where the link works once. With `expiresIn` the link is good for seven days.
- `renewToken` makes a copy of the link worthless as soon as the manager has opened it. The time starts again then: `expiresIn` on `decide` gives seven days for the answer. Without it that is one day, the default of the bean below.

## The email

```java
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.TableStates;

@Configuration
class LeaveConfig {
  /** Where a request waits for the manager. */
  @Bean
  HeldStates table(Database database) {
    return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofDays(1));
  }

  /** What Pause.email sends. */
  @Bean
  Outlet email(JavaMailSender sender) {
    return Outlet.email(mail -> {
      SimpleMailMessage message = new SimpleMailMessage();
      message.setTo(mail.target());
      message.setSubject("A request for leave");
      message.setText("https://hr.example/decide?wfs=" + mail.token());
      sender.send(message);
    });
  }
}
```

## The endpoint

```java
@RestController
@RequestMapping("/api/leave")
class LeaveController extends AtWorkflowController {
  LeaveController() {
    super("leave/ask");
  }

  /** Nobody decides about their own leave. The link stays good for the manager. */
  @Override
  protected void configure(WorkflowTrigger.Builder trigger) {
    trigger.beforeResume((state, strategy) -> {
      String user = SecurityContextHolder.getContext().getAuthentication().getName();
      if (strategy.equals("table")
          && state.context() instanceof Map<?, ?> request
          && user.equals(request.get("employee"))) {
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This is for your manager");
      }
    });
  }
}
```

`beforeResume` is asked before the link is used, so refusing someone does not use it up. Apart from that, whoever is signed in and has the link can decide.

## The pages

Both pages have the same form. The one for the employee starts the workflow, and the one the link leads to goes on with it:

```vue
<!-- /leave -->
<AsWfForm path="/api/leave" name="leave/ask" :types="types" />

<!-- /decide?wfs=… -->
<AsWfForm path="/api/leave" name="leave/ask" token-transport="query" :types="types" />
```

## What the requests look like

| Who | Sends to `/api/leave` | Gets |
| --- | --- | --- |
| employee | `{"wfid": "leave/ask"}` | the first form, and a token `wfs` |
| employee | `{"wfs": "…", "input": {"formData": {"days": 3, "manager": "mia@hr.example"}}}` | `{"sent": true, "outlet": "email"}` |
| employee | `{"wfs": "<from the link>"}` | 403 |
| manager | the same | the second form, and a new token |
| manager | the same once more | 410 `WF_EXPIRED` |
| manager | `{"wfs": "…", "input": {"formData": {"answer": "yes"}}}` | `{"finished": true, "message": {"level": "success", "text": "Thank you, your answer is stored."}}` |

With 0 days, the first form comes back with "At least one day" at its field.

## See also

- [Forms and actions](/workflows/forms)
- [States and links](/workflows/states)
