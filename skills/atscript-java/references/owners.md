# Rows of many customers (`@db.table.ownedBy`)

A model with `@db.table.ownedBy 'tenantId'` gives no row until somebody says whose rows are meant. The annotation, its fields, views and existing tables: skill `atscript-db`.

```java
class InvoiceController extends AtTableController<Invoice> {
  private final Rows<Invoice> invoices;

  InvoiceController(Database database) {
    super(Invoice.TYPE, database);
    this.invoices = Rows.of(Invoice.TYPE, database()); // the method, not the parameter
  }

  @Override
  protected Object rowOwner() {
    return CurrentTenant.id(); // your own; throw to refuse the request
  }
}
```

In services and jobs: `Rows.of(Invoice.TYPE, database.of(Map.of("tenantId", "acme")))`.

## Rules

| # | Rule |
| --- | --- |
| 1 | A controller of an owned table or view without `rowOwner()` stops the app at start. |
| 2 | In a controller use `database()`, also for `Rows` kept in a field: it is bound to the owner of each request. The `database` of the constructor refuses owned tables with `OWNER_MISSING`. |
| 3 | `rowOwner()` returns the value of the field, or a `Map` by names. The map is a must for several fields **and** on a table without an owner (there it decides whose related rows `$with` loads). |
| 4 | `ALL_OWNERS` from `rowOwner()` and `database.ofAll()` are the only ways to all rows. Only for the operator, reports, imports. New rows must name their owner there. |
| 5 | null, `""` and texts with blanks around them are `OWNER_INVALID` (500), never "all". Refuse an unknown user yourself, with 401. |
| 6 | Do not add `tenantId` to filters, rows or `ReadRules`: it is added and filled in. Another owner in a body is 400 `OWNER_MISMATCH`. |
| 7 | A row of somebody else answers like a missing one: 404, `matchedCount` 0. |
| 8 | A bound database cannot be bound again: `acme.of(…)` and `acme.ofAll()` throw. |
| 9 | Not covered: SQL of your own (`JdbcTemplate`), tables without an owner such as the table of the customers. Roles and rules still decide what a user may do. |
| 10 | Put the owner into every `@db.index.unique`: else a conflict tells that somebody else has the value. |
| 11 | Vector search on MongoDB: put `@db.search.filter '<index>'` on the owner field, else small owners get too few rows. |
| 12 | `UserTable.keeping(…)` is refused for owned users with the `database()` of a controller: whose they are may change. |

## See also

- [controllers.md](controllers.md), [rows.md](rows.md), [roles.md](roles.md)
- https://java.atscript.dev/tables/owners, https://db.atscript.dev/api/row-owner
