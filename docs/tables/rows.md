---
outline: deep
---

# Tables in Your Own Code

`Rows` lets the code of a Java app read and change the rows of an Atscript table: typed records come out, plain maps by the names of the model go in. It is for services, jobs and actions; clients use the [table controllers](/tables/controllers).

## Reading rows

```java
Rows<Order> orders = Rows.of(Order.TYPE, database);

List<Order> open = orders.find(Map.of("status", "open"));
Optional<Order> one = orders.first(Map.of("id", 7));
List<Order> page = orders.find(Map.of("status", "open"), Take.first(20).byDescending("createdAt").skip(40));
List<Order> full = orders.find(Map.of("status", "open"), Take.ALL.with("customer", "lines.product"));
long late = orders.count(Map.of("dueAt", Map.of("$lt", now)));
```

Values are written as the records have them: a `BigDecimal` for a `decimal`, a `long` for a `long`, a constant of a generated enum. The text clients send (`"12.50"`, `"open"`) works too. A `double` for a `decimal` is refused, as it is not exact.

```java
orders.insert(Map.of("status", Order.Status.OPEN, "total", new BigDecimal("12.50")));
orders.find(Map.of("total", Map.of("$gte", new BigDecimal("500"))));
```

Filters are those of the [query language](https://db.atscript.dev/api/filters) as maps: `$gt`, `$in`, `$or`, and `$some` for related rows. Related rows are loaded only when `Take.with` names their relation. `Rows.of` also takes a view, for reading only, but not one with `@db.compute.host` fields: its controller fills these.

`filterOf("id", text)` gives the filter for an id that comes as a text, from a URL or a token; it is empty when the text can be no value of that field.

### Filters

| Filter | Finds |
| --- | --- |
| `Map.of("status", "open", "total", Map.of("$gte", 100))` | both conditions |
| `Map.of("status", Map.of("$in", List.of("open", "paid")))` | one of several values |
| `Map.of("dueAt", Map.of("$gte", now, "$lt", tomorrow))` | a range |
| `Map.of("$or", List.of(Map.of("status", "open"), Map.of("total", Map.of("$gt", 40))))` | one condition or the other |
| `Map.of("note", Map.of("$exists", false))` | rows without a value |
| `Map.of("name", Map.of("$regex", "/^d/i"))` | texts that begin with a D |
| `Map.of("customer", Map.of("$some", Map.of("city", "Gouda")))` | orders of customers in Gouda |
| `Map.of("lines", Map.of("$none", Map.of()))` | orders without lines |

`Map.of` takes no null and at most ten pairs. Use a `HashMap` for more.

## Writing rows

| Method | Does |
| --- | --- |
| `insert(row)`, `insertMany(rows)` | stores new rows and gives their ids; what a row leaves out gets its default |
| `replace(record)` | puts a record in place of the stored one; refused with 409 when its version is outdated |
| `update(patch)` | changes the row the patch names by its key: `Map.of("id", 7, "status", "late")` |
| `updateMany(filter, patch)` | applies one patch to all rows of a filter |
| `removeMany(filter)` | removes all rows of a filter, and sees to those that refer to them |
| `touch(keys)` | for a model with `@db.column.version`: counts versions up, so that whoever read the rows before cannot write them any more. Each key has the id and the version you expect |

Patches take the same operators as PATCH requests: `Map.of("stays", Map.of("$inc", 1))`, `Map.of("tags", Map.of("$insert", List.of("new")))`. In `updateMany` they work on each row by itself.

`$inc`, `$dec` and `$mul` keep the [limits of the model](/tables/requests#count), such as `@expect.min 0`: a result outside of them throws a `ValidationException`. In `updateMany` one such row refuses the whole call, and no row is changed.

## Example: a service that sells something

It takes the pieces from the stock and stores an order with its line. Both happen, or neither:

```java
@Service
class OrderService {
  private final Database database;
  private final Rows<Order> orders;
  private final Rows<Product> products;

  OrderService(Database database) {
    this.database = database;
    this.orders = Rows.of(Order.TYPE, database);
    this.products = Rows.of(Product.TYPE, database);
  }

  Order place(long customerId, long productId, int pieces) {
    return database.transaction(() -> {
      Product product = products.first(Map.of("id", productId)).orElseThrow();
      // takes them only if there are enough, also when two orders come at once
      long taken = products.updateMany(
          Map.of("id", productId, "stock", Map.of("$gte", pieces)),
          Map.of("stock", Map.of("$inc", -pieces))).matched();
      if (taken == 0) {
        throw new SoldOut(product.name());
      }
      Object id = orders.insert(Map.of(
          "customerId", customerId,
          "total", product.price().multiply(BigDecimal.valueOf(pieces)),
          "lines", List.of(Map.of("productId", productId, "pieces", pieces))));
      return orders.first(Map.of("id", id)).orElseThrow();
    });
  }
}
```

`SoldOut` is an exception of the app. Lines inside an order need `@db.depth.limit 1` on the model `Order`.

## Some rows at a time

With a limit, `updateMany` and `removeMany` write the first rows of an order only. A result of 0 means that no row matches any more:

```java
while (sessions.removeMany(Map.of("expiresAt", Map.of("$lt", now)), Take.first(1000)) > 0) {}
```

For `updateMany` such a loop ends only when the patch takes the rows out of the filter.

## Rules, checks and transactions

`Rows` asks no [rules](/access/rules): the app sees and may write everything. Rows are validated as those of clients are; a refused write throws `RequestException` or `ValidationException`, which a controller answers with the right status. A filter that names an unknown field is refused.

For work on behalf of a user, `orders.within(scope, writeRules, readRules)` gives the same rows without those outside a filter, asks the `WriteRules` for every write, and lets the `ReadRules` say which related rows there are. Hidden fields are not looked at. With [role-based access control](/access/) that is `access.rows(orders, grant)`. `touch` is not available there.

Each call is stored as a whole or not at all. Several belong together in `database.transaction(() -> …)`, or in a `@Transactional` method on SQL databases.

## See also

- [Generated records and validation](/models/)
- [Databases](/tables/databases)
- [What is Atscript for Java](/guide/)
