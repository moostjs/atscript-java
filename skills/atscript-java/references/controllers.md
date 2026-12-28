# controllers (tables, views and lists over HTTP)

| Extend | For |
| --- | --- |
| `AtTableController<T>` | reading and writing a table, or a view with `@db.view.writable` |
| `AtReadOnlyTableController<T>` | views, and tables clients may not write |
| `AtListController<T>` | a fixed list from memory: `super(Status.TYPE, List.of(new Status("open", "Open")))` |
| `AtPresetsController<T>` | [saved table views](presets-openapi.md) |

It is an ordinary Spring bean: `@RestController`, `@RequestMapping`, constructor `super(X.TYPE, database)`, endpoints of your own beside it.

## Endpoints

| Request | Answer |
| --- | --- |
| `GET /query?status=open&$sort=-total&$limit=20` | a list; totals with `$groupBy`, a number with `$count` |
| `GET /pages?$page=2&$size=20` | `{data, page, itemsPerPage, pages, count}` |
| `GET /one/7`, `GET /one?id=7` | a row or 404 |
| `GET /geo?$center=4.9,52.4` | the nearest rows; needs `@db.index.geo` |
| `POST /query`, `/pages`, `/geo` with `{"q": "<text after ?>"}` | as the `GET`, for a query too long for a URL. JSON only, up to 1 MB; `#` as `%23` |
| `POST` a row or a list | 201 `{insertedId}`, or `{insertedCount, insertedIds}` |
| `PATCH` / `PUT` a row or a list, with the key in the body | `{matchedCount, modifiedCount}`; PUT replaces |
| `DELETE /7`, `DELETE ?id=7` | `{deletedCount}` |
| `GET /meta`, `GET /meta/actions/7` | the table for a UI; what one row can have now |

Filters, `$with`, `$select`, operators of a PATCH: skill `moostjs/atscript-db`. With curl use quotes and `-g`.

## What to override

| Method | For |
| --- | --- |
| `rules()`, `writeRules()`, `actionRules()`, `writable()` | permissions by hand: [rules.md](rules.md). Never together with the roles starter |
| `decorateRows(rows)` | extra keys in answers, with names that start with `$` |
| `computeHost(rows, fields)` | the `@db.compute.host` fields of a view |
| `returnsStored()` | an insert may answer with the stored row for `Prefer: return=representation` |
| `resolveRowIds(ids, use)` | old ids that still lead to a row |
| `embedding()` | another model for vector search than the `Embedding` bean |

## Rules

| # | Rule |
| --- | --- |
| 1 | `PATCH` and `PUT` of a missing row answer 200 with `matchedCount: 0`. A user whose role reaches only some rows gets a 404. |
| 2 | `PUT` clears what the client leaves out. Use `PATCH` for a form that shows some of the fields. |
| 3 | `decorateRows` sees rows as the request asked for them: a field `$select` leaves out is not there. Test with `row.get(…) instanceof …`. |
| 4 | An endpoint of your own that returns `List<T>` from `Rows` passes by `rules()` and shows hidden fields. Limit it with `within`, or `access.rows` and a map of the fields to show. |
| 5 | Return true from `returnsStored()` only if all who may insert may read too. |
| 6 | Several controllers for one model: mark the one for clients with Spring's `@Primary`, or no foreign key finds its rows. |
| 7 | A form offers rows for a foreign key only if the related model has a controller too. |
| 8 | Filtering by related rows (`customer=$some(city=Delft)`) needs `@db.rel.filterable`, related rows inside a write `@db.depth.limit`. With the latter clients can write the other table through this one, and the rules of its controller are not asked. |
| 9 | `resolveRowIds` returns one id for each, in the same order, unknown ones unchanged; look up with `use.within(filter)`, or a hidden row takes the place of a visible one. It is not called for the rows of a PUT or PATCH. |
| 10 | On MongoDB `$inc`, `$dec`, `$mul` on a foreign key are refused: send the value. |
| 11 | `@db.mongo.timeseries` tables are only inserted into and read (400 `INSERT_ONLY`), and `WriteRules.check()` refuses every write there: use `guard()`. |
| 12 | `@db.table.appendOnly` tables take inserts and reads only (400 `INSERT_ONLY` for the rest), from clients, through related rows and from `Rows`. Their foreign keys need `@db.rel.onDelete 'restrict'`. SQL of the app is not stopped. |
| 13 | A long query comes as `POST` and runs the `GET` inside the server: Spring Security has to let `POST` pass for `/query`, `/pages`, `/geo` to all who may read. The rule for the `GET` is asked too; interceptors run twice. |
| 14 | More than 5,000 conditions or 30,000 values in one query are a 400. |
| 15 | A `POST` endpoint of the app at `…/query`, `/pages` or `/geo` stays, and the table is then read by `GET` only. |

## Errors

`{message, statusCode, code, errors: [{path, message, code}]}`. Decide by `code`: messages are translated. An invalid row has codes in `errors` only, a refused action a `reason`.

| Status, code | When |
| --- | --- |
| 400, `MIN_LENGTH` and others in `errors` | the row is not valid; all errors at once |
| 400 `UNKNOWN_FIELD` | a name that is wrong, or hidden from this user |
| 400 `RELATION_NOT_FILTERABLE` | no `@db.rel.filterable` |
| 400 `FK_VIOLATION`, `FK_MISSING` at the field | the row it refers to is not there |
| 404 `NOT_FOUND` | no such row for this user |
| 409 `CONFLICT` with `UNIQUE`, `FK_RESTRICT` | a taken key; rows still refer to it. Own text for a taken key: `@db.index.unique 'email', 'This email address is already in use'` (then `custom: true`; a translator finds it by the text) |
| 409 `RULE_VIOLATION` | a trigger, `CHECK` or MongoDB validator refused the write; its text is in the log, and in `getMessage()` of the `RequestException` |

An exception of the app: throw `ValidationException` for the 400 of a form, or Spring's `ResponseStatusException`.

## Encrypted fields and vector search

- `@db.encrypted` needs a bean `new FieldCipher("k1", Map.of("k1", key))` with 32-byte keys. Keep old keys in the map while values sealed with them exist. For a field that was plain before: `.readingPlainValues()`. The build and `asc db sync` need the key too, in `atscript.config.mjs`:

  ```js
  import { DbSpace } from '@atscript/db'
  import { BetterSqlite3Driver, SqliteAdapter } from '@atscript/db-sqlite'
  // in place of db: { adapter, connection }
  db: () => {
    const driver = new BetterSqlite3Driver('shop.db')
    return new DbSpace(() => new SqliteAdapter(driver), {
      encryption: { defaultKeyId: 'k1', keys: { k1: process.env.APP_KEY } },
    })
  },
  ```

- `$vector` needs an `Embedding` bean, `(text, table, index) -> double[]`, with the model that made the vectors in the table. PostgreSQL with pgvector, SQL Server 2025, or MongoDB with Atlas; not on SQLite, MySQL, MariaDB or SQL Server 2022.

See also: [actions.md](actions.md), https://java.atscript.dev/tables/controllers, https://java.atscript.dev/tables/requests
