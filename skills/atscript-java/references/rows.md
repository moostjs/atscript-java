# rows (tables in your own code)

`Rows<T>` is for services, jobs and actions: records come out, maps with the names of the model go in. There is no session and no lazy loading. For a report in SQL use `JdbcClient` beside it.

```java
Rows<Order> orders = Rows.of(Order.TYPE, database);

orders.find(Map.of("status", "open"), Take.first(20).byDescending("createdAt").skip(40).with("customer", "lines.product"));
Optional<Order> one = orders.first(Map.of("id", 7));
long late = orders.count(Map.of("dueAt", Map.of("$lt", now)));
Object id = orders.insert(Map.of("customerId", 1, "total", new BigDecimal("12.50")));
orders.update(Map.of("id", 7, "status", "late"));
orders.updateMany(Map.of("status", "open"), Map.of("status", "late")).matched();
orders.removeMany(Map.of("status", "cancelled"));
```

| Method | Note |
| --- | --- |
| `insert`, `insertMany` | give the ids; what is left out gets its default |
| `update(patch)` | finds the row by the key in the patch |
| `replace(record)` | the whole row; 409 when its `@db.column.version` is outdated |
| `updateMany`, `removeMany` | with `Take.first(n)` only the first rows |
| `touch(keys)` | counts versions up; only with `@db.column.version`, each key with the id and the expected version |
| `filterOf(field, text)` | the filter for an id from a URL or token; empty when the text cannot be one |

Filters are maps with `$gt`, `$gte`, `$lt`, `$ne`, `$in`, `$or`, `$exists`, `$regex` (`"/^d/i"`), and for related rows `$some` and `$none`. Patches take `$inc`, `$insert` and the others of a PATCH. All of them: skill `moostjs/atscript-db`.

## Several writes together

```java
Order place(long customerId, long productId, int pieces) {
  return database.transaction(() -> {
    Product product = products.first(Map.of("id", productId)).orElseThrow();
    // the condition is in the filter: right also when two orders come at once
    long taken = products.updateMany(
        Map.of("id", productId, "stock", Map.of("$gte", pieces)),
        Map.of("stock", Map.of("$inc", -pieces))).matched();
    if (taken == 0) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Sold out");
    }
    Object id = orders.insert(Map.of(
        "customerId", customerId,
        "total", product.price().multiply(BigDecimal.valueOf(pieces)),
        "lines", List.of(Map.of("productId", productId, "pieces", pieces))));   // needs @db.depth.limit 1 on Order
    return orders.first(Map.of("id", id)).orElseThrow();
  });
}
```

## Rules

| # | Rule |
| --- | --- |
| 1 | **No roles and no rules are asked**: it sees and writes everything, hidden fields too. For a user: `access.rows(orders, grant)` ([roles.md](roles.md)), or `orders.within(scope, writeRules, readRules)`. |
| 2 | `within` limits rows, not fields: the records still have what the user may not see. Do not return them as they are. |
| 3 | Without a `Take`, `find` loads all rows. |
| 4 | Related rows are null unless `Take…with("relation")` names them. |
| 5 | `Map.of` takes no null and ten pairs at most. To clear a field put null into a `HashMap`. |
| 6 | `BigDecimal` or text for a `decimal`; a `double` is refused. A `long`, an enum constant or their text for the others. |
| 7 | `update` of a missing row throws nothing: look at `matched()`. |
| 8 | The rows are validated as those of clients. A refused write throws `RequestException` or `ValidationException`, which a controller answers with the right status: do not wrap them. |
| 9 | Several writes belong into `database.transaction(…)`, or on SQL into a `@Transactional` method. `@Transactional` does nothing for MongoDB tables. Catch a refused write outside of it, never inside: PostgreSQL then fails the whole transaction, MongoDB runs the work again, the others store the rest. |
| 10 | On MongoDB the work of a transaction may run again: send no email and call no other service in it. Without a replica set nothing is undone. |
| 11 | A loop of `updateMany(filter, patch, Take.first(500))` ends only if the patch takes the rows out of the filter. `removeMany` with a limit is safe to loop until 0. |
| 12 | `$inc`, `$dec`, `$mul` keep `@expect.min`/`max` and their kin: past a limit a `ValidationException` (`FIELD_OP_MIN`, `FIELD_OP_MAX` …), and in `updateMany` one such row refuses all. A `$gte` filter only for this is not needed, but tells "sold out" by `matched()` instead of an exception. |
| 13 | A view can be read, not written. `Rows` cannot read a view with `@db.compute.host` fields. |

See also: https://java.atscript.dev/tables/rows
