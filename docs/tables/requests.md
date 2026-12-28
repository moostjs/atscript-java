---
outline: deep
description: "Requests to an Atscript table controller in Java and their answers: filters, sorting, pages, related rows, totals, writes and errors."
---

# Requests and Answers

What a [table controller](/tables/controllers) answers, request by request. The Atscript tables in the browser send these for you; you need them for a program, a test or `curl`.

The examples use two tables:

```atscript
@db.table 'customers'
export interface Customer {
    @meta.id
    @db.default.increment
    id: number.int
    @expect.minLength 2
    name: string
    @db.index.unique 'email'
    email: string.email
    city?: string
}

@db.table 'orders'
// an order can be stored together with its lines
@db.depth.limit 1
export interface Order {
    @meta.id
    @db.default.increment
    id: number.int
    @db.rel.FK
    customerId: Customer.id
    @db.rel.to
    // clients may filter orders by their customer
    @db.rel.filterable
    customer?: Customer
    @db.default 'open'
    status: 'open' | 'paid' | 'shipped' | 'cancelled'
    total: decimal
    @db.rel.from
    @db.rel.filterable
    lines?: OrderLine[]
}
```

An order line has an `orderId`, a `productId` and a number of `pieces`. Fields that are left out below to save room have `…`.

## Send one with curl

Quotes keep the shell away from `$` and `&`, and `-g` keeps curl away from `{}`:

```bash
curl -g 'http://localhost:8080/api/orders/query?status=open&$sort=-total&$limit=20'
```

```json
[
  { "id": 1, "customerId": 1, "status": "open", "total": "31.23" },
  { "id": 2, "customerId": 2, "status": "open", "total": "6.24" }
]
```

A `decimal` is text, so that no digit is lost.

## Find rows

| After `/api/orders/query?` | Finds |
| --- | --- |
| `status=open` | one value |
| `status{open,paid}` | one of several values |
| `total>=10&total<100` | both conditions |
| `(status=open^total>40)` | one condition or the other |
| `customer=$some(city=Delft)` | orders of customers in Delft |
| `lines=$some(productId=2)` | orders with this product in a line |
| `status=open&$count` | only the number: `2` |

For customers, `name~=/^a/i` finds names that begin with an A, and `city=null` those without a city. All operators are described under [URL query syntax](https://db.atscript.dev/http/query-syntax).

## Choose fields and load related rows

```
GET /api/orders/query?$select=id,total&$with=customer($select=name),lines($with=product($select=name))&$limit=1
```

```json
[{
  "id": 1,
  "total": "31.23",
  "customer": { "id": 1, "name": "Ann" },
  "lines": [
    { "id": 1, "orderId": 1, "productId": 1, "pieces": 1, "product": { "id": 1, "name": "Teapot" } },
    { "id": 2, "orderId": 1, "productId": 2, "pieces": 1, "product": { "id": 2, "name": "Cup" } }
  ]
}]
```

## Pages

```
GET /api/orders/pages?$page=1&$size=2&$sort=id&$select=id,status
```

```json
{
  "data": [{ "id": 1, "status": "open" }, { "id": 2, "status": "open" }],
  "page": 1, "itemsPerPage": 2, "pages": 2, "count": 3
}
```

## Totals

```
GET /api/orders/query?$groupBy=status&$select=status,count(*):orders,sum(total):total&$sort=status
```

```json
[
  { "status": "open", "orders": 2, "total": "37.47" },
  { "status": "shipped", "orders": 1, "total": "49.98" }
]
```

Orders in several currencies cannot be added up. When the model names the field with the currency, by `@db.amount.currency.ref 'currency'` or for amounts in cents `@db.amount.minor.ref 'currency'`, a total has to have `currency` in its `$groupBy`, else the answer is 400. See [Amounts and units](https://db.atscript.dev/api/quantities).

Tiles, charts and tables with groups in the browser send these requests themselves: see [Tiles, Charts and Totals](/tables/totals).

## A query too long for a URL {#long}

Servers refuse a long URL, Tomcat from 8 KB for the whole head of a request. A filter with hundreds of ids gets there. Send the same text in the body of a `POST` to the same path:

```
POST /api/orders/query
Content-Type: application/json

{ "q": "id{17,23,42}&$sort=-id&$limit=10" }
```

`/pages` and `/geo` take it too, and so do [fixed lists](/tables/controllers#atlistcontroller-for-fixed-lists). The answer is the one of the `GET`, because the server runs the `GET` for it: rules, roles and methods you override count without a change. The Atscript client in the browser switches to `POST` by itself.

- **The body may have up to 1 MB.** A longer one is a 413. More than 5,000 conditions or 30,000 values are a 400, in a URL as well.
- **The whole query stands in the body.** Write `#` as `%23`, as in a URL. A plain `#`, a line break or a query in the address of the `POST` is a 400.
- **Spring Security has to let the `POST` pass.** If your rules open these paths for `GET` only, add `POST` for `/query`, `/pages` and `/geo`: they change nothing. Your rule for the `GET` is asked too.
- **Interceptors run twice**, for the `POST` and for the `GET`. One that counts requests counts two. A servlet filter sees the `POST` only.
- **A `POST` endpoint of your own at the same path stays.** The table is then read by `GET` only, and the client keeps to that.

## Write rows

An order with its lines is stored as a whole or not at all:

```
POST /api/orders
{ "customerId": 1, "total": "31.23", "lines": [{ "productId": 1, "pieces": 1 }, { "productId": 2, "pieces": 1 }] }

201 { "insertedId": 1 }
```

A change names the row by its key and has only what changes. A list changes several rows:

```
PATCH /api/orders
{ "id": 1, "status": "paid" }

200 { "matchedCount": 1, "modifiedCount": 1 }
```

```
PATCH /api/products
[{ "id": 1, "stock": { "$inc": -1 } }, { "id": 2, "stock": { "$inc": -2 } }]

200 { "matchedCount": 2, "modifiedCount": 2 }
```

### Count up and down {#count}

`$inc` adds, `$dec` subtracts and `$mul` multiplies. The database calculates, so two requests at once never lose a change. An empty field counts as 0.

The result has to keep the limits of the model. With `@expect.min 0` on `stock` and one piece left:

```
PATCH /api/products
{ "id": 1, "stock": { "$dec": 2 } }

400 { "message": "stock: The result must be at least 0",
      "errors": [{ "path": "stock", "code": "FIELD_OP_MIN", "params": { "min": 0 }, … }], … }
```

- **Nothing is written then**, and in a list no other row either. Requests at the same time cannot pass a limit together.
- **The other codes** are `FIELD_OP_MAX`, `FIELD_OP_EXCLUSIVE_MIN` and `FIELD_OP_EXCLUSIVE_MAX`. The answer names the limit, never the stored number.
- **A field with a limit that the user cannot read takes no operator**, because "refused or not" would tell its number step by step. The answer is always a 400 `FIELD_OP_UNREADABLE`. This is about fields with `@db.writeOnly` and those hidden by a [rule](/access/rules) or a [role](/access/roles#count). A plain number can still be written.

### Change related rows

One more line for an order that is there:

```
PATCH /api/orders
{ "id": 2, "lines": { "$insert": [{ "productId": 1, "pieces": 2 }] } }
```

`matchedCount` 0 means that there is no such row, or none this user may see. (A user whose [role](/access/) reaches only some rows gets a 404 instead.) Remove a row with `DELETE /api/customers/2`.

## When something is wrong

An invalid row gets all its errors at once, each with the path of its field:

```
POST /api/customers
{ "name": "C", "email": "nobody" }

400
{
  "message": "name: Expected minimum length of 2 characters, got 1 characters",
  "statusCode": 400,
  "errors": [
    { "path": "name", "message": "Expected minimum length of 2 characters, got 1 characters", "code": "MIN_LENGTH", … },
    { "path": "email", "message": "Invalid email format.", "code": "EMAIL", … }
  ],
  …
}
```

| Request | Answer |
| --- | --- |
| a customer with an address that is taken | 409 `CONFLICT`; in `errors`, `UNIQUE` at `email` |
| an order of a customer that is not there | 400 `FK_VIOLATION`; in `errors`, `FK_MISSING` at `customerId` |
| `DELETE` a customer who has orders | 409 `CONFLICT`; in `errors`, `FK_RESTRICT` |
| a change of a row of an [append-only table](/tables/databases#append-only-tables) | 400 `INSERT_ONLY` |
| a write that a [rule in the database](/tables/databases#rules-in-the-database) refuses | 409 `RULE_VIOLATION` |
| `$dec` below the `@expect.min` of a field | 400 `FIELD_OP_MIN` ([more](#count)) |
| `query?nme=Ann` | 400 `UNKNOWN_FIELD` |
| `one/99` | 404 `NOT_FOUND` |
| a filter by a relation without `@db.rel.filterable` | 400 `RELATION_NOT_FILTERABLE` |

Programs should read the [code](https://db.atscript.dev/http/errors), not the message: messages can be [translated](/models/#messages-in-other-languages).

### Your own text for a value that is taken {#taken}

`Value must be unique` tells a user little. Write your own text after the name of the index:

```atscript
@db.index.unique 'email', 'This email address is already in use'
email: string.email
```

The answer is still a 409 `CONFLICT` with `UNIQUE` at `email`. Its `message` is your text now, and `custom: true` marks it as yours. An index over several fields has one text, at any one of its fields. You can change it without a sync of the database, and translate it like any other text of the model.

## See also

- [Table controllers](/tables/controllers)
- [Tables in your own code](/tables/rows)
- [Actions](/tables/actions)
