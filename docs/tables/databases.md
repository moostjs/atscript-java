---
outline: deep
---

# Databases

Atscript tables in Java run on PostgreSQL, SQLite, MySQL, MariaDB, SQL Server and MongoDB with the same models and the same HTTP answers. The adapter named in `atscript.config` when the Java classes are generated must be the one of the database the app uses.

## What each database needs

| Database | Tested with | Spring dependency | Address |
| --- | --- | --- | --- |
| PostgreSQL | 17 | `spring-boot-starter-jdbc` | `spring.datasource.url` |
| SQLite | the one inside the driver | `spring-boot-starter-jdbc`, `org.xerial:sqlite-jdbc` | `jdbc:sqlite:app.db?foreign_keys=true&transaction_mode=IMMEDIATE` |
| MySQL | 8.4 | `spring-boot-starter-jdbc`, `com.mysql:mysql-connector-j` | `spring.datasource.url` |
| MariaDB, 11.4 or newer | 11.4, 11.8 | `spring-boot-starter-jdbc`, `org.mariadb.jdbc:mariadb-java-client` | `spring.datasource.url` |
| SQL Server, 2022 or newer | 2022, 2025 | `spring-boot-starter-jdbc`, `com.microsoft.sqlserver:mssql-jdbc` | `spring.datasource.url` |
| MongoDB | 8.0 | `spring-boot-starter-mongodb` | `spring.mongodb.uri`, with a database name |

The PostgreSQL driver comes with `atscript-db`. The two parameters of the SQLite address are required: without foreign keys the library refuses the connection. On MySQL before 8.0.28, totals by day, month or another part of a time work in UTC only: with another time zone the answer is 501 `BUCKET_TZ_UNAVAILABLE`.

The same choice is made in `atscript.config.mjs`, for the classes and for `asc db sync`:

::: code-group

```js [PostgreSQL]
import dbPlugin from '@atscript/db/plugin'
import { PostgresPlugin } from '@atscript/db-postgres/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), PostgresPlugin()],
  db: { adapter: '@atscript/db-postgres', connection: 'postgresql://shop:secret@localhost:5432/shop' },
}
```

```js [MySQL, MariaDB]
import dbPlugin from '@atscript/db/plugin'
import { MysqlPlugin } from '@atscript/db-mysql/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), MysqlPlugin()],
  db: { adapter: '@atscript/db-mysql', connection: 'mysql://shop:secret@localhost:3306/shop' },
}
```

```js [SQL Server]
import dbPlugin from '@atscript/db/plugin'
import { MssqlPlugin } from '@atscript/db-mssql/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), MssqlPlugin()],
  db: { adapter: '@atscript/db-mssql', connection: 'mssql://shop:secret@localhost:1433/shop?trustServerCertificate=true' },
}
```

```js [SQLite]
import dbPlugin from '@atscript/db/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin()],
  db: { adapter: '@atscript/db-sqlite', connection: 'shop.db' },
}
```

```js [MongoDB]
import dbPlugin from '@atscript/db/plugin'
import { MongoPlugin } from '@atscript/db-mongo/plugin'

export default {
  rootDir: 'src/main/atscript',
  plugins: [dbPlugin(), MongoPlugin()],
  db: { adapter: '@atscript/db-mongo', connection: 'mongodb://localhost:27017/shop?replicaSet=rs0' },
}
```

:::

And in `application.properties`:

::: code-group

```properties [PostgreSQL]
spring.datasource.url=jdbc:postgresql://localhost:5432/shop
spring.datasource.username=shop
spring.datasource.password=${DB_PASSWORD}
```

```properties [MySQL]
spring.datasource.url=jdbc:mysql://localhost:3306/shop
spring.datasource.username=shop
spring.datasource.password=${DB_PASSWORD}
```

```properties [MariaDB]
spring.datasource.url=jdbc:mariadb://localhost:3306/shop
spring.datasource.username=shop
spring.datasource.password=${DB_PASSWORD}
```

```properties [SQL Server]
spring.datasource.url=jdbc:sqlserver://localhost:1433;databaseName=shop;trustServerCertificate=true
spring.datasource.username=shop
spring.datasource.password=${DB_PASSWORD}
```

```properties [SQLite]
spring.datasource.url=jdbc:sqlite:shop.db?foreign_keys=true&transaction_mode=IMMEDIATE
```

```properties [MongoDB]
spring.mongodb.uri=mongodb://localhost:27017/shop?replicaSet=rs0
```

:::

`trustServerCertificate=true` is for a SQL Server on your own computer, which signs its certificate itself. Leave it out for a hosted server.

## Search by database

| | PostgreSQL | SQLite | MySQL, MariaDB | SQL Server | MongoDB |
| --- | --- | --- | --- | --- | --- |
| Text search (`@db.index.fulltext`) | yes | yes | yes | with Full-Text Search | yes |
| Search near a point (`@db.index.geo`) | with PostGIS | yes | yes | yes | yes |
| Atlas Search (`@db.mongo.search.*`) | – | – | – | – | with Atlas |
| Vector search (`@db.search.vector`) | with pgvector | no | no | 2025 | with Atlas |

`/meta` tells clients which of them a table has. Vector search needs an `Embedding` bean, which turns the search text into a vector. It has to use the model that also made the vectors in the table:

```java
@Bean
Embedding embedding(@Value("${app.embedding-url}") String url) {
  RestClient service = RestClient.create(url);
  return (text, table, index) ->
      service.post().body(Map.of("text", text)).retrieve().body(double[].class);
}
```

Here a service of your own answers `{"text": "…"}` with a list of numbers.

## Atlas Search and vector search on MongoDB

Both need MongoDB Atlas, or the local Atlas image `mongodb/mongodb-atlas-local`. `asc db sync` creates the search indexes. On any other MongoDB server such a query is answered with 400 `NOT_SUPPORTED`; everything else works there.

- A table with several search indexes takes `$index=<name>`. `$fuzzy` allows typing mistakes, as the index says by default.
- Atlas updates its indexes a moment after a write, so a new row is not found at once.
- A vector search looks at 10,000 nearest rows at most: `$skip` and `$limit` together may not be more, else the answer is 400.
- `$sort` on a vector search reorders the rows it found.

## MariaDB

MariaDB uses the adapter of MySQL: the generated classes are the same, and so is `atscript.config`, with a `mysql://` address. Only the driver and the address of Spring differ.

- Calendar groups in another time zone than UTC need the time zone tables of the server. Load them once with `mariadb-tzinfo-to-sql /usr/share/zoneinfo | mariadb -u root -p mysql`; until then the answer is 501 `BUCKET_TZ_UNAVAILABLE`.
- From MariaDB 11.6.2 on, a transaction that changes a row another one has changed in the meantime is refused with 503 `SERIALIZATION_FAILURE`. The client may send the request again.
- Leave the SQL mode `ONLY_FULL_GROUP_BY` off, as it is by default: with it MariaDB refuses some sorted totals.

## SQL Server

SQL Server 2022 and newer. Read about these before you create your tables:

- **Text ignores upper and lower case**, as the database is set up by default: `email=ann@example.com` finds `Ann@example.com`, and a unique field takes only one of the two. For exact text put [`@db.column.collate 'binary'`](https://db.atscript.dev/api/collation) on the field.
- **Atscript runs the delete rules.** `cascade` and `setNull` work for requests and for `Rows`. A `DELETE` in SQL of your own is refused while other rows refer to the row.
- **A search finds a new row a few seconds later**, because SQL Server updates its full-text index in the background. The index needs the feature Full-Text Search on the server and a primary key of one field; on other tables `$search` looks in the [`@db.column.searchable`](https://db.atscript.dev/search/fallback) fields.
- **Turn on `READ_COMMITTED_SNAPSHOT`**, once per database: `ALTER DATABASE shop SET READ_COMMITTED_SNAPSHOT ON`. Without it reads and writes wait for each other.

And some limits:

- On SQL Server 2022, `$regex` takes only what a `LIKE` can say, such as `^Ann`. Other patterns are answered with 400 `INVALID_QUERY`. SQL Server 2025 takes them, in a database with the compatibility level 170.
- `$snippet` is refused with 400 `NOT_SUPPORTED`, as on MySQL.
- Calendar groups need no setup. SQL Server has the time zones of Windows: for [a few zones](https://db.atscript.dev/adapters/mssql-time#zone-differences), such as `America/Havana`, some groups differ from other databases. A zone it does not have is answered with 501 `BUCKET_TZ_UNAVAILABLE`.
- Leave `XACT_ABORT` off, as it is by default: with it every refused write ends its whole transaction.

[SQL Server](https://db.atscript.dev/adapters/mssql) in the documentation of Atscript DB lists the column types and the annotations of `MssqlPlugin`.

## Append-only tables

For a ledger, an audit log or incoming events: rows are inserted and read, and never changed or deleted.

```atscript
@db.table 'ledger_entries'
@db.table.appendOnly
export interface LedgerEntry {
    @meta.id
    @db.default.uuid
    id: string

    @db.rel.FK
    @db.rel.onDelete 'restrict'
    accountId: Account.id

    amount: decimal
}
```

`PUT`, `PATCH` and `DELETE` answer 400 `INSERT_ONLY`, `/meta` does not offer them, and `Rows` refuses them in your own code too. Everything else works as on any table: `$onConflict=ignore`, transactions, rules, and inserting entries together with their account. A write of the account that would change or remove entries is refused.

- A foreign key of such a table cannot `cascade` or `setNull`: the build stops and says so. With `restrict` an account with entries cannot be deleted.
- It holds for writes through Atscript. SQL of your own is not stopped; for that, use a trigger in the database.

## Rules in the database

A write that a trigger, a `CHECK` or, on MongoDB, the validator of the collection refuses is answered with 409 `RULE_VIOLATION` and a neutral text. What the database said goes to the log. Your own code gets it from the exception:

```java
try {
  orders.insert(row);
} catch (RequestException e) {
  if ("RULE_VIOLATION".equals(e.body().get("code"))) {
    log.info("{}", e.getMessage()); // the text of the trigger; e.getCause() is the driver's exception
  }
  throw e;
}
```

On PostgreSQL, a `RAISE EXCEPTION` with an `ERRCODE` of its own is no such rule: it stays the error of the driver.

On SQL Server, refuse with `THROW`. A `RAISERROR` without a `ROLLBACK` answers 409 as well, but SQL Server keeps the row.

## Time series

A model with `@db.mongo.timeseries` is a [time series collection](https://db.atscript.dev/adapters/mongodb-time-series) on MongoDB, and an ordinary table with the same rules elsewhere: its rows are inserted and read, and never changed.

| Request | Answer |
| --- | --- |
| `GET /query`, `GET /pages`, `POST /` | as for any table; the time is a number in milliseconds |
| `PUT`, `PATCH`, `DELETE`, `$onConflict=ignore` | 400 `INSERT_ONLY` |
| a nested write from a related row | 400 `INSERT_ONLY` |
| any write in a transaction | 400 `INSERT_ONLY` |

A row has no id, so `/meta` offers no `one`. The app removes rows by filter, with `Rows`:

```java
readings.removeMany(Map.of("sensorId", 7, "at", Map.of("$lt", before)));
```

`WriteRules.check()` reads the stored rows back, which a series cannot do: writes are refused with it. Use `guard()`, which sees the rows before they are stored.

## Transactions

A write request is stored as a whole or not at all, with its related rows. `database.transaction(() -> …)` does the same for application code; on SQL databases `@Transactional` works too.

Catch the error of a write outside of the transaction, not in it. Inside, the databases differ:

| | After an error your code catches inside the transaction |
| --- | --- |
| PostgreSQL | every further call fails, and so does the transaction |
| MySQL, MariaDB, SQL Server, SQLite | the transaction goes on without that write |
| MongoDB | the work runs again, for up to two minutes |

A write with several statements, such as a row with its related rows, may be refused after a part of it is stored. That part cannot be undone alone: the transaction then ends with the error of the write, also when your code catches it.

When MySQL, MariaDB or SQL Server has undone the whole transaction, as after a deadlock, further calls and the transaction itself fail with the same error, `DEADLOCK`. The same holds on SQLite after a trigger with `RAISE(ROLLBACK, …)`, and on SQL Server after a trigger with `THROW` or `ROLLBACK`.

MongoDB does not check references itself: the library looks up the row a foreign key names before it writes. So `$inc`, `$dec` and `$mul` on a foreign key are refused there with 400 `NOT_SUPPORTED`; send the new value instead.

On MongoDB, transactions need a replica set; on a standalone server every write stands alone. MongoDB may run a transaction's work again after a conflict, so the work passed to `database.transaction` must do nothing outside the database that may not happen twice.

## Encrypted fields

`@db.encrypted` fields need a `FieldCipher` bean with 32-byte keys. Values are sealed with AES-256-GCM in the same format the TypeScript server uses, so both can share a database.

```java
@Bean
FieldCipher cipher(@Value("${app.key}") String key) {
  return new FieldCipher("k1", Map.of("k1", key));
}
```

The Atscript tools need the key as well, or the build and `asc db sync` stop with "has no encryption configuration". Give them a [connection of your own](https://db.atscript.dev/sync/configuration#your-own-connection) in `atscript.config.mjs`, here for SQLite:

```js
import { DbSpace } from '@atscript/db'
import { BetterSqlite3Driver, SqliteAdapter } from '@atscript/db-sqlite'

// in the config, in place of db: { adapter, connection }
db: () => {
  const driver = new BetterSqlite3Driver('shop.db')
  return new DbSpace(() => new SqliteAdapter(driver), {
    encryption: { defaultKeyId: 'k1', keys: { k1: process.env.APP_KEY } },
  })
},
```

What an encrypted field cannot do, such as being searched, is under [Encrypt Fields](https://db.atscript.dev/api/encryption#limits).

New values get the key named first; keep older keys in the map while values sealed with them exist. `readingPlainValues()` accepts values stored before the field was encrypted.

## See also

- [Setup](/guide/setup)
- [What is Atscript for Java](/guide/)
