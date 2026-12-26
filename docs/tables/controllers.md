---
outline: deep
---

# Table Controllers

A Spring controller that extends `AtTableController` serves a table to Atscript clients: `/meta`, `/query`, `/pages`, `/one`, and POST, PUT, PATCH and DELETE. The requests and answers are those `@atscript/db-client` and the Atscript tables and forms use.

## AtTableController

```java
@RestController
@RequestMapping("/api/customers")
class CustomerController extends AtTableController<Customer> {
  CustomerController(Database database) {
    super(Customer.TYPE, database);
  }
}
```

`AtReadOnlyTableController` has the reading half, for tables clients may not write and for views. A view marked `@db.view.writable` can use `AtTableController`: it reads the view and writes to its table.

## Add to it

The controller is an ordinary Spring bean. This one marks late orders for the page, and has an endpoint of its own beside those for the table:

```java
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.spring.AtTableController;

@RestController
@RequestMapping("/api/orders")
class OrderController extends AtTableController<Order> {
  private final Rows<Order> orders;

  OrderController(Database database) {
    super(Order.TYPE, database);
    this.orders = Rows.of(Order.TYPE, database);
  }

  /** Keys that start with $ are for clients: here to mark late orders. */
  @Override
  protected void decorateRows(List<Map<String, Object>> rows) {
    long now = System.currentTimeMillis();
    for (Map<String, Object> row : rows) {
      if (row.get("dueAt") instanceof Number due && due.longValue() < now) {
        row.put("$late", true);
      }
    }
  }

  /** An endpoint of your own beside the others: GET /api/orders/late */
  @GetMapping("/late")
  List<Order> late() {
    return orders.find(
        Map.of("status", "open", "dueAt", Map.of("$lt", System.currentTimeMillis())),
        Take.first(50).by("dueAt").with("customer"));
  }
}
```

A row then comes as `{"id": 2, "status": "open", …, "$late": true}`. `decorateRows` gets the rows as the request asked for them, so a field that `$select` leaves out is not there.

## Endpoints

| Request | Answer |
| --- | --- |
| `GET /query?level=gold&$sort=name&$limit=20` | the rows; totals with `$groupBy` |
| `GET /pages?$page=2&$size=20` | `{data, page, itemsPerPage, pages, count}` |
| `GET /geo?$center=4.9,52.4` | the nearest rows, with `$distance`; needs `@db.index.geo` |
| `GET /one/7`, `GET /one?id=7` | one row, or 404 |
| `POST /query`, `/pages`, `/geo` with `{"q": "…"}` | as the `GET`, for a [query too long for a URL](/tables/requests#long) |
| `POST` a row or a list | 201 with `insertedId`, or `insertedCount` and `insertedIds` |
| `PUT` a row or a list | replaces by primary key |
| `PATCH` a patch or a list | changes by primary key; `{"stays": {"$inc": 1}}` works |
| `DELETE /7`, `DELETE ?id=7` | `{deletedCount}` |
| `GET /meta` | fields, relations, controls and actions for clients |

[Requests and answers](/tables/requests) shows them with real rows.

## What a controller may override

- `rules()`, `writeRules()`, `actionRules()`: what the signed-in user may do, see [Rules](/access/rules).
- `rowOwner()`: whose rows a request works on, for a table that [many customers share](/tables/owners).
- `writable()`: the writes `/meta` tells clients about.
- `computeHost(rows, fields)`: fills `@db.compute.host` fields of a view.
- `decorateRows(rows)`: adds keys that start with `$` to the rows of an answer.
- `returnsStored()`: lets an insert answer with the stored row for `Prefer: return=representation`.
- `resolveRowIds(ids, use)`: finds rows by ids they had before, see below.
- `embedding()`: the model that turns a search text into a vector; by default the `Embedding` bean.

## Old ids that still lead to a row

Where an id can change, such as a code that is renamed and still is in links, override `resolveRowIds` of the controller. It gets the ids a client sent and returns the ones the rows have now, one for each and in the same order:

```java
@Override
protected List<?> resolveRowIds(List<?> ids, RowIdUse use) {
  return ids.stream().map(id -> id instanceof String code ? current(code, use) : id).toList();
}

private String current(String code, RowIdUse use) {
  if (tickets.count(use.within(Map.of("code", code))) > 0) {
    return code;
  }
  return renamed.first(Map.of("old", code)).map(Renamed::code).orElse(code);
}
```

- It is called once per request, for `/one`, `/meta/actions`, `DELETE` and the ids of an action; not for the rows of a PUT or PATCH. `use.purpose()` says which.
- An id is the text of the path, or a `Map` of the fields of a key (`?code=T-1`). For an action it is always a `Map`.
- Return an id that names a row, or that is unknown, unchanged. `use.within(filter)` limits a lookup to the rows the user may see, so a hidden row does not take the place of a visible one.
- Rules and scopes apply to the row that is found. Methods get its current id; refusals and summaries name rows by the id the client sent, also when two of them lead to the same row.
- An answer of another length, or one that is no key of the table, is a server error (500).

## AtListController for fixed lists

A list that is in no database can be chosen from like a table, for a field that refers to its model (`status: Status.id`):

```java
@RestController
@RequestMapping("/api/statuses")
class StatusController extends AtListController<Status> {
  StatusController() {
    super(Status.TYPE, List.of(new Status("open", "Open"), new Status("done", "Done")));
  }
}
```

## Several controllers for one model

`/meta` tells clients at which path the rows of a related model are found, so a form can offer them for a foreign key. The path is that of the controller of the related model. Where a model has several controllers, mark the one clients should use with Spring's `@Primary`; without it, `/meta` names none of them.

## Errors

Refused requests are answered with 400 when they are invalid, 403 when they are not allowed, 404 for a missing row, 409 for a taken key, a reference that would break or an outdated version. A PUT or PATCH of a row that is not there is no error: it answers 200 with [`matchedCount` 0](/tables/requests#write-rows).

Most answers have a `code` for programs beside the `message`. An invalid row has a `code` for each entry of `errors` instead, and a refused action a `reason`. See [examples](/tables/requests#when-something-is-wrong) and [all codes](https://db.atscript.dev/http/errors).

## See also

- [Requests and answers](/tables/requests)
- [Tables in your own code](/tables/rows)
- [Saved table presets](/tables/presets)
- [Actions](/tables/actions)
- [Setup](/guide/setup)
- [JSON Schema and OpenAPI](/models/openapi)
