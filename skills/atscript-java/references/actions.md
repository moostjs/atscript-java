# actions (buttons that run your methods)

A method of a table controller with `@AtAction`. `/meta` lists it, Atscript tables show it, and the server checks ids, form and rights before the method runs.

```java
@PostMapping("/actions/cancel")
@AtAction(value = "cancel", label = "Cancel", intent = "negative", fields = "status")
Map<String, Object> cancel(@ActionId long id, @ActionInput CancelForm form) {
  orders.update(Map.of("id", id, "status", "cancelled", "note", form.reason()));
  return Map.of("message", "Order " + id + " is cancelled");   // the UI shows `message`
}

@AtRefusal("cancel")
String tooLate(ActionRow order) {   // null: allowed; a text: the reason
  return "shipped".equals(order.string("status")) ? "Shipped already" : null;
}
```

`CancelForm` is an exported interface in a `.as` file. Request: `POST {"ids": {"id": 2}, "input": {"reason": "…"}}`.

| Parameter | The action is for |
| --- | --- |
| `@ActionId long id`, or `ActionRow row` | one row |
| `@ActionId List<Long> ids`, or `List<ActionRow> rows` | several, up to `maxIds` (1,000) |
| `ActionTarget target` | several, in batches |
| none of these | the whole table |
| `@ActionInput Form form` | adds a form |
| `ActionRun run` | the whole request |

Settings of `@AtAction`: `icon`, `intent` (`positive`, `negative`, `warning`, `primary`, `secondary`), `description`, `order`, `byDefault` (a click on the row), `prompt` (`$1` is the id; a second text for several rows, `$N` their number), `shortcut`, `fields`, `skipRefused`, `maxIds`, `queryTarget`, `maxRows`, `batchSize`.

## All rows that match a query

```java
@PostMapping("/actions/remind")
@AtAction(value = "remind", label = "Remind", fields = "customerId", queryTarget = true)
Map<String, Object> remind(ActionTarget target) {
  for (List<ActionRow> batch : target.batches()) {
    for (ActionRow order : batch) {
      if (!reminded(order.integer("customerId"))) {
        target.fail(order, "No address");   // the others go on
      }
    }
  }
  return target.summary();                  // {matched, processed, skipped, failed}
}
```

## Actions from elsewhere

- `@AtClientAction(value = "open", label = "Open", level = Level.ROW, navigate = "/orders/$1")` on the controller: opens a page. `post` names another endpoint; with neither the client app handles the name. `Level` is `dev.atscript.db.TableAction.Level`.
- `@AtActionsFrom(value = OrderController.class, actions = "cancel", ids = "id=orderId")` on the controller of a view offers the actions of a table. `ids` is `key of the table=field of the view`. The rules, roles and refusals of the table's controller count.

## Rules

| # | Rule |
| --- | --- |
| 1 | It has to be a `@PostMapping` with one path, not private, in a table controller; no `@RequestBody`. An action with an `@AtRefusal` has to name `fields`. Otherwise the app does not start. |
| 2 | **An action opens no transaction.** With several writes make it `@Transactional`, or use `database.transaction`. |
| 3 | `ActionRow` has the id and the `fields` the annotation names. Reading another field throws. |
| 4 | `@AtRefusal` is asked for every row of every list: only `fields`, no database, no HTTP call. |
| 5 | **Without a refusal, an `ActionRow` or a scope nothing looks the row up**: the method also runs for an id that is not there. Look at `matched()`. |
| 6 | A refusal is checked before the method, not with the write. Where it matters put the condition into the filter of `updateMany`. |
| 7 | One refused row of several refuses the whole request (409), unless `skipRefused = true`. An `ActionTarget` always leaves them out. |
| 8 | `queryTarget` and `skipRefused` are for actions on several rows only. The batches can be read once, and `summary()` has to be returned. With `@Transactional` a batch that fails undoes all. |
| 9 | A key of several fields comes as a `Map<String, Object>`. |
| 10 | With roles, running by ids needs the right to the action, not to read the rows; by a query it needs both. |
| 11 | Who may run it: `Access…actions("cancel")` in a role, `actionRules()` by hand, or `@PreAuthorize`, which `/meta` does not know, so the button stays. |

See also: [rules.md](rules.md), [roles.md](roles.md), https://java.atscript.dev/tables/actions
