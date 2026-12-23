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

Rows with a refusal are left out and named in the summary. If a batch fails, the answer tells which rows were done, unless the method is `@Transactional`: then none are.

## Actions that run elsewhere

`@AtClientAction` on the controller lists an action the server does not run there: `navigate` opens a page, `post` names another endpoint, and with neither the client app handles the name itself.

## Actions of a table on a view

`@AtActionsFrom(OrderController.class)` offers the actions of a table on the controller of a view that shows its rows. The rules and refusals of the table's controller apply. `ids = "id=orderId"` says which field of the view is the key of the table where the names differ.

## See also

- [Rules](/access/rules)
- [Table controllers](/tables/controllers)
