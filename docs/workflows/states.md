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
StateStrategy table(Database database) {
  return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofDays(1));
}
```

The name of the bean, here `table`, is what steps know it by. The duration is how long a workflow waits by default.

- Workflows begin with sealed states where `atscript.workflow.secret` is set. `run.keepIn("table")` in a step goes over to the table from then on.
- Without the secret and with only one such bean, all workflows use that one.
- The table has a hash of each token. Reading the table gives nobody a link that works.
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

The client that asked gets `{ sent: true }` and no token: it goes only into the email. On the page of the link, `<AsWfForm>` with `token-transport="query"` reads it from the address and goes on.

`Outlet` is an interface, for other ways to tell someone, such as a text message.

## A link without a request

An app can start a workflow itself and make the link:

```java
WorkflowTrigger.Minted link = workflowsController.mint("users/invite", invite, Duration.ofDays(7));
send("https://shop.example/invitation?wfs=" + link.token());
```

A form that is asked for again does not make this link last longer.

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
| `tokenCookie(secure)` | the browser keeps the token in an HttpOnly cookie; `<AsWfForm token-transport="cookie">` |
| `context((id, body) -> …)` | what a workflow knows at first |
| `beforeResume`, `beforeKeep`, `around` | checks before a token is used or a state is kept, and something around each request, as a transaction |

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
