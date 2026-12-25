---
outline: deep
---

# Workflow States and Links

Where a workflow is kept while it waits, and how someone else goes on with it from a link. The [overview](/workflows/) has a whole workflow.

## In the token, or in a table

| | `SealedStates` | `HeldStates` |
| --- | --- | --- |
| Where the state is | in the token, encrypted | in a table; the token is random |
| Setup | `atscript.workflow.secret` | a table and a bean |
| A token can be used | again and again until it is over | once: with each request it is taken out, and stored again if the workflow goes on |
| For | asking for things | links in emails, and everything that must not happen twice |

::: warning
Whoever has a copy of a sealed token can repeat the step it waits at. Before a step that pays, creates or lets someone in, go over to a stored state.
:::

## Store states in a table

The model comes with `@atscript/java`. Make a table of it, generate the classes and run `asc db sync`:

```atscript
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@db.table 'workflow_states'
export interface WorkflowState extends AsWfStateRecord {
    @meta.id
    @db.default.uuid
    id: string
}
```

```java
@Bean
HeldStates table(Database database) {
  return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofDays(1));
}
```

The name of the bean, here `table`, is what steps know it by. The duration is how long a workflow waits by default.

- Workflows begin with sealed states where `atscript.workflow.secret` is set. `run.keepIn("table")` in a step goes over to the table from then on.
- One such bean is enough for the app. With the [sign-in starter](/users/#the-beans), which needs one as well, it is the same bean: with two of them the app does not start.
- Without the secret and with only one such bean, all workflows use that one.
- The table has a hash of each token: reading the table gives nobody a link that works. The contexts are in it as plain text, so keep no passwords or codes there, only their hashes.
- A Java and a TypeScript server can share the table, if the latter has `hashHandles` on.

Workflows nobody went on with stay in the table. Remove them now and then:

```java
@Scheduled(cron = "0 0 4 * * *")
void clean() {
  states.removeOver(Duration.ofDays(7));
}
```

`states` is the `TableStates`: make it a bean of its own for this.

A field of the table can have a value of the context, to find workflows by:

```atscript
@wf.store.fromContext 'email'
@db.index.plain 'email_idx'
email?: string
```

## Waiting for an email

A step returns a `Pause` to wait for something else than a form. This one sends a link:

```java
@AtStep(value = "send", expiresIn = "7d")
Pause send(Invite invite, StepRun<Invite> run) {
  if (invite.sent) {
    return null;
  }
  invite.sent = true;
  run.keepIn("table");
  return Pause.email(invite.email, "invitation", Map.of("name", invite.name));
}
```

The next request comes to the same step again. So the step notes that it has sent the email, and goes on the second time.

What sends emails is a bean:

```java
@Bean
Outlet email(JavaMailSender sender) {
  return Outlet.email(mail -> sender.send(
      message(mail.target(), "https://shop.example/invitation?wfs=" + mail.token())));
}
```

The link is good for seven days. How long the workflow waits once it was opened is up to the step it leads to:

- With `run.renewToken()` the time starts again. `expiresIn` on that step says how long, or else the default of the bean counts.
- Without it the seven days are the end of the workflow too.

On a step with a form, the time of `expiresIn` also starts again with each answer that has errors. When a code is over belongs in the context, as a time the step checks.

The client that asked gets `{ sent: true }` and no token: it goes only into the email. On the page of the link, `<AsWfForm>` with `token-transport="query"` reads it from the address and goes on.

::: warning Links that let someone in
- Go over to a stored state before you send one, as `keepIn("table")` does here.
- Call `run.renewToken()` in the step that has the link opened. The browser gets another token, and a copy of the link is worth nothing any more.
- Call it as well in a step where someone types a code or a password. Otherwise whoever started the workflow can send them a link to its form, and go on with the token when the code was right.
- Take the token out of the address once it is used: `<AsWfForm persist-token="session" @link-used="…">`. Send `Referrer-Policy: no-referrer` with the page.
- For a forgotten password, answer an unknown address as you do a known one, and as fast: send the email outside of the request.
- Limit how many emails a client can ask for. Starting a workflow costs nothing.
:::

`Outlet` is an interface, for other ways to tell someone, such as a text message.

## A link without a request

An app can start a workflow itself and make the link:

```java
WorkflowTrigger.Minted link = workflowsController.mint("users/invite", invite, Duration.ofDays(7));
send("https://shop.example/invitation?wfs=" + link.token());
```

The link works once. Where workflows begin with sealed states, it is kept in the table all the same. With no such table, or with several, `mint` says so; a fourth argument names the strategy. A form that is asked for again does not make the link last longer.

## Settings of a controller

Override `configure` to change how a controller works:

```java
@Override
protected void configure(WorkflowTrigger.Builder trigger) {
  trigger
      .resumeOnly("users/invite")
      .restoreAfter(e -> e instanceof ResourceAccessException, 3);
}
```

| Setting | Does |
| --- | --- |
| `resumeOnly(ids)`, `startOnly(ids)` | further workflows, which clients can only go on with, or only start, here |
| `block(ids)` | never these |
| `startIn(id -> name)` | which strategy a workflow begins with |
| `restoreAfter(which, times)` | a used token is good again after such a failure. The step is done once more, so it must bear that |
| `tokenCookie(secure)` | the browser keeps the token in an HttpOnly cookie; `<AsWfForm token-transport="cookie">`. Browsers drop cookies over 4 KB: use stored states with it. A client of your own sends answers without `wfid`: a request that names the workflow shows the form that waits again, and its `input` is not used |
| `context((id, body) -> …)` | what a workflow knows at first |
| `beforeResume`, `beforeKeep` | checks before a token is used or a state is kept |
| `around` | something around each request, as a measurement. Not a transaction: a step that fails would make its token good again and forget what was counted |

## When the app changes

A workflow waits at a place in the list of steps. If a new version of the app has another step in that place, the workflow is over, and its client is told so with a 410. Add steps at the end, or in a workflow with a new id, to let the old ones go on.

## Answers to refused requests

| Status | `code` | When |
| --- | --- | --- |
| 400 | `WF_MISSING` | neither a token nor a workflow is named |
| 403 | `WF_FORBIDDEN` | the workflow cannot be used here |
| 404 | `WF_NOT_FOUND` | there is no such workflow |
| 410 | `WF_EXPIRED`, `WF_INVALID_TOKEN` | the token is used up, over or none |

`<AsWfForm>` offers to start over after a 410.

## See also

- [Workflows](/workflows/)
- [Forms and actions](/workflows/forms)
- [All settings](/reference/settings#workflows)
