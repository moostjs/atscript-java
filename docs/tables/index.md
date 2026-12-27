---
outline: deep
---

# Tables

A model with `@db.table` can be served to clients by a controller, and read and changed by your own code. Both work with the same generated class, and apply the same validation, defaults and checks.

```java
@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  ProductController(Database database) {
    super(Product.TYPE, database);
  }
}
```

`Database` is a bean of the starter, made from the application's `DataSource` or MongoDB client.

A request then looks like this:

```
GET /api/products/query?kind=tea&stock>0&$sort=-price&$limit=20
```

The browser rarely writes such queries by hand: `@atscript/db-client` and the Atscript tables do. The whole language is described under [URL query syntax](https://db.atscript.dev/http/query-syntax), and is the same for Java.

## What each page covers

- [Table Controllers](/tables/controllers): the endpoints, what to override, fixed lists.
- [Requests and Answers](/tables/requests): filters, pages, totals, writes and errors, with their JSON.
- [Tiles, Charts and Totals](/tables/totals): what the browser shows of sums and groups.
- [Actions](/tables/actions): buttons for rows and tables that run your methods.
- [Saved Table Presets](/tables/presets): what users save of their columns, filters and sorting.
- [Tables in Your Own Code](/tables/rows): `Rows`, for services and jobs.
- [Rows of Many Customers](/tables/owners): one table for all of them, where nobody sees the rows of another.
- [Rows Without a Network](/tables/offline): which tables the browser may keep.
- [Databases](/tables/databases): what each one needs and can do.

Who may see and change what is decided under [Access Control](/access/). Without roles or rules, a table controller lets everyone who reaches its path read and write everything.

## Conventions

- Names of fields are those of the model, with a dot for a field of an object: `address.city`.
- `decimal` and `long` values are text in JSON, so that no digit is lost.
- Refused requests get `{message, statusCode, …}`, most with a `code` for programs. An invalid row has a `code` for each entry of `errors` instead, and a refused action a `reason`.
- A write is stored as a whole or not at all, with its related rows.
