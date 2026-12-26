---
outline: deep
---

# Rows of Many Customers

Where many customers share a table, one forgotten filter shows a customer the rows of another. Name the field that says whose a row is, and no query can forget it:

```atscript
@db.table 'invoices'
@db.table.ownedBy 'tenantId'
export interface Invoice {
    @meta.id
    id: string

    tenantId: Tenant.id
    number: number.int
    state: string
}
```

What the field may be, views, and adding an owner to a table that has rows already are described under [The Owner of a Row](https://db.atscript.dev/api/row-owner). It is the same for Java.

## In a controller

The controller says whose rows a request works on. Without `rowOwner()` the app does not start:

```java
@RestController
@RequestMapping("/api/invoices")
class InvoiceController extends AtTableController<Invoice> {
  private final Rows<Invoice> invoices;

  InvoiceController(Database database) {
    super(Invoice.TYPE, database);
    this.invoices = Rows.of(Invoice.TYPE, database());
  }

  @Override
  protected Object rowOwner() {
    return CurrentTenant.id(); // your own: reads the signed-in user
  }

  @PostMapping("/actions/pay")
  @AtAction(value = "pay", label = "Pay")
  void pay(@ActionId String id) {
    invoices.update(Map.of("id", id, "state", "paid"));
  }
}
```

- `rowOwner()` returns the id, or a map with the name of its field: `Map.of("tenantId", id)`. With the map one method can serve all your controllers.
- `rowOwner()` is asked once per request. Throw an exception to refuse the request, such as a `ResponseStatusException` with 401.
- All endpoints then work on the rows of this owner: lists, `/one`, totals, related rows, writes and [actions](/tables/actions).
- **`database()` is the database for the owner of the request.** Use it for your own code in the controller, and not the `database` of the constructor: that one gives no rows of such a table. `Rows` made of it can be kept, as above.
- A row of somebody else gets the answer of a row that does not exist: 404, or `matchedCount` 0 for PATCH and PUT.
- A new row may leave the owner out: it is filled in. A body that names another one is refused with 400 and the code `OWNER_MISMATCH`.
- `/meta` marks the field `readOnly`, so forms do not ask for it.

A controller for the operator of the app returns `ALL_OWNERS` from `rowOwner()`, and serves the rows of everybody. A new row must name its owner there.

A table without an owner may lead to rows that have one, as `Tenant` to its invoices. Its controller may override `rowOwner()` too, to say whose related rows `$with` loads. It returns a map: `Map.of("tenantId", CurrentTenant.id())`. Without it such a request is refused.

The owner decides which rows there are. What a user may do with them is still decided by [roles or rules](/access/).

## In your own code

A service or a job gets a database for one customer:

```java
Database acme = database.of(Map.of("tenantId", "acme"));

Rows<Invoice> invoices = Rows.of(Invoice.TYPE, acme);
invoices.find(Map.of("state", "open"));                          // those of acme
invoices.insert(Map.of("id", "i1", "number", 1, "state", "open")); // tenantId is filled in
invoices.updateMany(Map.of("state", "open"), Map.of("state", "sent"));
```

`database.ofAll()` gives the rows of all owners, for reports and imports. Search your code for `ofAll(` and `ALL_OWNERS` to find every place that reaches them. Call both on the injected `database`: one that has an owner already, as `database()` of a controller, refuses another.

| Refused with | When |
| --- | --- |
| `OWNER_MISSING` (500) | nobody said whose rows are meant, or a related table has other owner fields |
| `OWNER_INVALID` (500) | the owner is null, an empty text, a text with blanks around it, or no value of the field |
| `OWNER_MISMATCH` (400) | a row to be stored names another owner |

The first two are mistakes of the app. The client learns no more than that the owner is not known or not valid; the log has the reason.

## An owner of several fields

Repeat the annotation, and give a map with all of them: `database.of(Map.of("tenantId", "acme", "bookId", 2025))`. `rowOwner()` returns such a map, too.

## What it does not cover

- **SQL of your own**, through a `JdbcTemplate` or the like, sees all rows.
- **Tables without an owner**, such as `Tenant` itself: limit them with [roles or rules](/access/).
- **Unique values.** Put the owner in every unique index. Without it, a conflict tells a customer that somebody else has the value.
- **Deleting along foreign keys** follows the key, whoever owns the rows.
- **Searching by meaning on MongoDB** looks for the nearest rows of all owners first, so a small customer may get too few. Add `@db.search.filter 'name of the index'` to the owner field: then only the rows of the customer are looked at.

## See also

- [Table Controllers](/tables/controllers)
- [Tables in Your Own Code](/tables/rows)
- [The Owner of a Row](https://db.atscript.dev/api/row-owner): the annotation, views, existing tables
