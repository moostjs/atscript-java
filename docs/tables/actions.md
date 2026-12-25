---
outline: deep
---

# Actions

An action is a method of a table controller that clients see as a button of a table: annotate it with `@AtAction`. `/meta` lists it, Atscript tables show it, and the server checks the request before the method runs.

## An action for one row

```java
@PostMapping("/actions/ship")
@AtAction(value = "ship", label = "Ship", fields = "status", prompt = "Ship order $1?")
void ship(@ActionId long id) {
  orders.ship(id);
}

@AtRefusal("ship")
String notYet(ActionRow order) {
  return "paid".equals(order.string("status")) ? null : "Not paid yet";
}
```

`@AtRefusal` gives the reason a row cannot have the action now, or null when it can. It is asked for every row of a list, so it reads only the `fields` the action names, not the database. A refused row is answered with 409.

## An action with a form

The form is an Atscript model. The client shows it first, and the server checks what comes:

```atscript
@meta.label 'Cancel the order'
export interface CancelForm {
    @meta.label 'Reason'
    @meta.required 'Please give a reason'
    reason: string
}
```

```java
@PostMapping("/actions/cancel")
@AtAction(value = "cancel", label = "Cancel", intent = "negative", fields = "status")
Map<String, Object> cancel(@ActionId long id, @ActionInput CancelForm form) {
  orders.update(Map.of("id", id, "status", "cancelled", "note", form.reason()));
  return Map.of("message", "Order " + id + " is cancelled");
}

@AtRefusal("cancel")
String tooLate(ActionRow order) {
  return "shipped".equals(order.string("status")) ? "Shipped already" : null;
}
```

The user reads the `message` that is returned. The requests, for a client of your own:

```
POST /api/orders/actions/cancel
{ "ids": { "id": 2 }, "input": { "reason": "Ordered twice" } }

200 { "message": "Order 2 is cancelled" }
```

| Request | Answer |
| --- | --- |
| `input` without a reason | 400, with `Please give a reason` at `reason` |
| an order that was shipped | 409, with `"reason": "Shipped already"` |
| `GET /api/orders/meta/actions/3`: what can order 3 have? | `{"actions": […], "disabledReasons": {"cancel": "Shipped already"}}` |

The annotations are in `dev.atscript.spring`; `ActionRow`, `ActionTarget` and `ActionRun` in `dev.atscript.db`.

## What the parameters mean

| Parameter | The action is for |
| --- | --- |
| `@ActionId long id`, or `ActionRow` | one row |
| `@ActionId List<Long>`, or `List<ActionRow>` | several rows, up to `maxIds` |
| `ActionTarget` | several rows, given in batches |
| none of these | the whole table |

`@ActionInput Note note` adds a form: the client shows the form of that generated class first, and the input is validated. `ActionRun` is the whole request. A key of several fields comes as a `Map`. Where ids can change, [`resolveRowIds`](/tables/controllers) of the controller finds the row by an old one: the method gets the current id.

## All rows that match a query

With `queryTarget = true` a client may name a query instead of ids. `ActionTarget` hands the rows over in batches of `batchSize` and reports what happened:

```java
@PostMapping("/actions/close")
@AtAction(value = "close", label = "Close", queryTarget = true)
Map<String, Object> close(ActionTarget target) {
  for (List<ActionRow> batch : target.batches()) {
    orders.close(batch.stream().map(row -> row.integer("id")).toList());
  }
  return target.summary();
}
```

A client sends `{"query": {"q": "status=open"}}`, or `{"ids": [{"id": 1}, {"id": 2}]}` for some rows.

`target.fail(row, reason)` notes a row that did not work, and the others go on:

```java
@PostMapping("/actions/remind")
@AtAction(value = "remind", label = "Remind", queryTarget = true, fields = "customerId")
Map<String, Object> remind(ActionTarget target) {
  for (List<ActionRow> batch : target.batches()) {
    for (ActionRow order : batch) {
      if (!reminded(order.integer("customerId"))) {
        target.fail(order, "No address");
      }
    }
  }
  return target.summary();
}
```

A row has its id and the `fields` the action names. Reading another field is an error.

```json
{ "matched": 2, "processed": 1, "skipped": [], "failed": [{ "id": { "id": 2 }, "reason": "No address" }] }
```

Rows with a refusal are left out and named in the summary. If a batch fails, the answer tells which rows were done, unless the method is `@Transactional`: then none are.

## Actions that run elsewhere

`@AtClientAction` on the controller lists an action the server does not run there: `navigate` opens a page, `post` names another endpoint, and with neither the client app handles the name itself.

```java
import dev.atscript.db.TableAction.Level;

@AtClientAction(value = "open", label = "Open", level = Level.ROW, navigate = "/orders/$1")
class OrderController extends AtTableController<Order> { … }
```

`$1` is the id of the row.

## Actions of a table on a view

`@AtActionsFrom(OrderController.class)` offers the actions of a table on the controller of a view that shows its rows. The rules and refusals of the table's controller apply. `ids = "id=orderId"` says which field of the view is the key of the table where the names differ.

```java
@RestController
@RequestMapping("/api/order-board")
@AtActionsFrom(value = OrderController.class, actions = "cancel", ids = "id=orderId")
class OrderBoardController extends AtReadOnlyTableController<OrderBoard> {
  OrderBoardController(Database database) {
    super(OrderBoard.TYPE, database);
  }
}
```

## See also

- [Rules](/access/rules)
- [Table controllers](/tables/controllers)
