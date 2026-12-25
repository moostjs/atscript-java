---
outline: deep
---

# Workflows

A workflow is a form in several steps, such as a sign-up, an order or an approval. It stops when it needs something from a person and goes on with the next request, minutes or days later. Each step is a Java method, and each form an Atscript model. `<AsWfForm>` of `@atscript/vue-wf` shows the forms, as it does for a TypeScript server.

This page has a whole workflow. [Forms and actions](/workflows/forms) and [states and links](/workflows/states) go further.

## Setup

```kotlin
dependencies {
  implementation("dev.atscript:atscript-workflow-spring-boot-starter:0.1.4")
}
```

Workflows that wait are kept in an encrypted token the browser holds. The key is a secret of the app, the same for all its servers. Make one with `openssl rand -hex 32`:

```properties
atscript.workflow.secret=${WORKFLOW_SECRET}
# how long a workflow waits; 1h if not set
atscript.workflow.expires-after=30m
```

The annotations `@wf.*` in models need a plugin. Add `"@atscript/moost-wf": "^0.1.248"` to the `devDependencies` of `package.json`, and the plugin to `atscript.config.mjs`:

```js
import wf from '@atscript/moost-wf/plugin'

export default {
  plugins: [dbPlugin(), ui(), wf()],
}
```

This workflow also needs the table and the bean for [stored states](/workflows/states#store-states-in-a-table).

## The forms

The last model is the table for the result:

```atscript
@meta.label 'Who is coming?'
export interface GuestForm {
    @meta.label 'Name'
    @meta.required 'We need a name'
    name: string

    @meta.label 'Email'
    email: string.email
}

@meta.label 'How long?'
@wf.context.pass 'name'
export interface NightsForm {
    @meta.label 'Nights'
    @expect.min 1, 'At least one night'
    nights: number
}

@db.table 'stays'
export interface StayRow {
    @meta.id
    @db.default.increment
    id: number.int
    name: string
    nights: number
}
```

## The workflow

```java
@AtWorkflows("stays")
class Stays {
  static class Stay {
    String name;
    double nights;
  }

  private final Rows<StayRow> stays;

  Stays(Database database) {
    stays = Rows.of(StayRow.TYPE, database);
  }

  @AtFlow("new")
  Flow<Stay> stay() {
    return Flow.of(Stay.class).step("guest").step("nights").step("book");
  }

  @AtStep("guest")
  void guest(Stay stay, @StepInput GuestForm form) {
    stay.name = form.name();
  }

  @AtStep("nights")
  void nights(Stay stay, @StepInput NightsForm form, StepRun<Stay> run) {
    stay.nights = form.nights();
    // from here on a request works once: see "States and links"
    run.keepIn("table");
  }

  @AtStep("book")
  @Transactional
  public void book(Stay stay, StepRun<Stay> run) {
    stays.insert(Map.of("name", stay.name, "nights", stay.nights));
    run.finish(Finish.done().message(Finish.Level.SUCCESS, "See you soon!").go(Go.to("/stays")));
  }
}
```

- The class is a Spring bean. The id of the workflow is `stays/new`: what `@AtWorkflows` says, then what `@AtFlow` says.
- `Stay` is the **context**: what the workflow knows. Between requests it is kept as JSON, so it needs fields that can be written as JSON. A generated record or a `Map<String, Object>` will do as well.
- A step with `@StepInput` is done only when the form came without errors. Until then the client is asked for it.
- `keepIn("table")` keeps the workflow in a table instead of the browser's token. Do so before anything that must not happen twice: a token can be sent again. The table and its bean are described in [states and links](/workflows/states#store-states-in-a-table).
- A method that returns has the next step follow at once. Only a missing form or a [pause](/workflows/states#waiting-for-an-email) stops the workflow.

## The endpoint

```java
@RestController
@RequestMapping("/api/workflows")
class WorkflowsController extends AtWorkflowController {
  WorkflowsController() {
    super("stays/new");
  }
}
```

Only the workflows it names can be used there. An app may have several such controllers, as one for guests and one for users who are signed in.

::: warning Who may do it
The security of the app decides who reaches the endpoint. A workflow may go on in another session, or after a user was signed out, so a step that needs a right checks it itself.

`@PreAuthorize` works on steps, but a `@StepInput` is looked at before it: someone without the right still gets the form, and is refused when they send it. If the form itself is not for everyone, check the right in a step before it.
:::

## In the browser

```vue
<AsWfForm path="/api/workflows" name="stays/new" :types="types" @finished="done" />
```

Everything in the [client documentation](https://ui.atscript.dev/workflows/client) holds for a Java server.

## Conditions and loops

```java
Flow.of(Order.class)
    .step("address")
    .when(order -> order.company, invoice -> invoice.step("tax-number").step("invoice-address"))
    .loop(order -> !order.paid, payment -> payment
        .step("method")
        .step("charge")
        .breakIf(order -> order.attempts == 3))
    .step("/shared/thanks");
```

| Method | Does |
| --- | --- |
| `step(name)`, `step(name, condition)` | one step, perhaps left out |
| `when(condition, steps)` | several steps for one condition |
| `loop(condition, steps)` | repeats steps as long as the condition is true, asked before each round |
| `breakIf(condition)` | leaves the steps it is among, and the loop around them |
| `continueIf(condition)` | leaves out the rest of the steps it is among; a loop goes on with its next round |

A name that begins with `/` is a step of another class: `/shared/thanks` is `@AtStep("thanks")` in `@AtWorkflows("shared")`. Its context parameter then has to be a class or interface that the context of each such workflow extends.

A loop that runs 10,000 rounds without a pause is stopped as one that never ends. The first argument after the condition sets another number.

## The end

`run.finish(…)` says what the client is told when the workflow is over. Without it that is only that it is over.

| Call | Effect |
| --- | --- |
| `Finish.done()`, `Finish.with(data)` | the workflow is over; `data` comes with the `finished` event. The client gets all of it, written as your other answers are |
| `Finish.aborted("too-late")` | it did not come to its end; the reason is for programs |
| `.message(level, text)` | what the user reads |
| `.go(Go.to("/home"))` | goes there at once; also `Go.reload()` and `Go.dismiss()` |
| `.goAfter(duration, go, "Go now")` | goes there after a countdown, with a button to go now |
| `.choose(first, others…)` | the user chooses among buttons |
| `.cookie(WorkflowCookie.of("session", token, duration))` | a cookie for the browser: HttpOnly, for HTTPS only, not sent by other sites |

Steps after the one that calls it are still done.

## When something goes wrong

What a step throws is answered as from any controller: a `ResponseStatusException` with its status, for example. With a token in the browser the user can send the form again. With a [stored state](/workflows/states) the token is used up by then, unless the controller says otherwise.

## See also

- [Example: an approval by email](/workflows/example)
- [Forms and actions](/workflows/forms)
- [States and links](/workflows/states)
- [Tables in your own code](/tables/rows)
- [All settings](/reference/settings#workflows)
