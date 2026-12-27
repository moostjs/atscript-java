# Plan

The goal: one Atscript model, one protocol and one UI, with a server in TypeScript or in Java. A
Java application can do what a TypeScript one can, and a client cannot tell them apart.

The TypeScript packages decide how things behave. Where Java differs on purpose, the difference is
written down next to the test that allows it.

## Done

Types and validation, the code generator, tables in PostgreSQL, MySQL, MariaDB, SQL Server, SQLite and MongoDB (reading,
writing, relations, totals, search, places, vectors, encryption, time series), actions, `/meta`, fixed lists,
translation, JSON Schema and OpenAPI, typed table access for application code, the Spring Boot
starter.

Access control (ARBAC): the recorded answers of the TypeScript controllers match for every role.
Search on MongoDB with Atlas Search and `$vectorSearch`. Saved table presets, for the unchanged Vue
table. Workflows, for the unchanged Vue workflow form: random ones answer random requests as those of
`@atscript/moost-wf` do.

Sign-in: users, sessions, passwords, second factors, trusted browsers, recovery, sign-up, invitations
and links, in the tables and with the forms of aooth. Random sign-ins are answered as `@aooth/auth-moost`
does, but for what [the documentation](docs/users/production.md) lists; the forms are tried in a browser
(`accounts-pilot`). It had a security review apart from its writing; no person has audited it yet.

## Next

| | Stage | Why here | Done when |
|---|---|---|---|
| 1 | **First release** | Maven Central, java.atscript.dev, Gradle and Maven plugins | An application can start from the public documentation alone |
| 2 | **OData** services as a table | Separate product with its own releases; its TypeScript version is still a preview | Decided when the TypeScript API is stable |

Schema sync stays in Node (`asc db sync`): it is a build step, not part of a running application.

## 1. First release

- Maven Central, under `dev.atscript`: the runtime, the query language, the tables, access control,
  workflows, sign-in, and the Spring Boot starters. npm: `@atscript/java`, the generator and the
  models it brings.
- A Gradle and a Maven plugin that generate the classes, so that an application writes no build code.
- java.atscript.dev: from an empty Spring Boot application to a table in the browser, then a page
  for each subject of the wiki.
- An example application that uses only what is published.

## Access control, as it is

### Modules

- `atscript-arbac`: roles, their evaluation, scopes and how they combine, and the rules for tables
  made from them. Plain Java, no Spring.
- `atscript-arbac-spring-boot-starter`: who the user is, which resource and action an endpoint is,
  and the answers when access is refused. Adding it turns access control on.

### How it works

1. A role is a list of rules: a resource, an action (both with `*` and `**`), and allow or deny. An
   allowing rule may have a scope, computed from the attributes of the user.
2. A denying rule wins over all others. The scopes of several allowing rules add up: rows match any
   of the filters, a field is hidden only if every role hides it.
3. A credential may narrow the user it belongs to, never widen: the rules are evaluated once for the
   user and once for the credential, and both must allow.
4. The scopes become the `ReadRules`, `WriteRules` and `ActionRules` the table controllers ask
   already. So there is one place where access is enforced, with or without ARBAC.

A scope can hold: `filter` and `check` for rows, a projection, `allowedFields` and `set` for writes,
`controls`, `with` for relations, `nestedWrites`, `checkRefs`.

### Decisions

- Resource and action names are those of TypeScript (`query`, `pages`, `getOne`, `insert`, …), so a
  policy reads the same in both languages. Roles themselves are code, written in each language.
- No separate controller class. With the starter present every table controller is governed, and
  without a role that allows it, it answers 403. Forgetting an annotation closes a table; it never
  opens one.
- Other controllers are governed when annotated with `@ArbacResource` or `@ArbacAction`. The rest
  stays with Spring Security.
- The user comes from Spring Security by default (name and authorities), so company SSO, Keycloak or
  LDAP work without aooth. An application replaces that with one bean.
- A relation follows the scope a role gives for it, otherwise what the user may read of the related
  table. No access there: the relation does not exist for this user.
- Everything not decidable is refused. An error while finding out who the user is refuses too, and
  its text is logged, not sent.

### Tests

- The combination of scopes: generated cases, answers recorded from `@aooth/arbac`.
- Controllers: the same roles and users on a TypeScript server; answers and `/meta` recorded, then
  compared.
- The security regressions of aooth, ported case by case.

## Sign-in, as it is

Built on Spring Security, not beside it.

| From aooth | From Spring |
|---|---|
| The flows, their forms and hooks, and the Vue components | Filters, sessions, CSRF protection, the security context |
| The formats: password hashes, tokens, the user model, so both languages can share one user table | Signing in with Google, GitHub and others |
| Codes of authenticator apps, codes by mail or SMS, passkeys, recovery codes, trusted devices, lockout, password rules | Being the OAuth server of other applications |

Signing in through others, and being the login server of other applications, is left to Spring
Security and Spring Authorization Server. A Java application can also use a TypeScript aooth server as
its OpenID Connect provider; this is tried and documented.

Not there yet: `deviceRecognition.passLockout` of aooth, by which a browser the user has signed in with
before does not wait for a lock that somebody else caused. It is off by default there.

## The owner of a row (`@db.table.ownedBy`)

As atscript-db 0.1.258 and aooth 0.2.92 have it. For 0.1.5.

- **Whose rows a table or view holds** is worked out by the generator (`table.ownership` of
  `@atscript/db`: the fields, or why a view cannot tell owners apart) and written into the layout. So
  are its refusals: a text that the database compares inexactly, a foreign key that would move a row.
- **The owner belongs to a `Database`**: `database.of(Map.of("tenantId", "acme"))` and
  `database.ofAll()` give the same database for these rows. A table with an owner refuses each row of a
  database without one (`OWNER_MISSING`). A controller gives its readers and writers a database that
  asks for the owner of the current request.
- **One guard each for reads and writes.** All statements go through `RowSource` and `RowStore`. For a
  table with an owner `of` wraps them: each filter gets the owner added, each row to be stored must hold
  it, a change must not name it. Related rows in one statement (`$some`, `$every`, junctions) get it
  where `FilterSql` and `MongoFilter` make their subquery.
- **Before the guard** the owner is filled into new rows, nested ones too, and one that differs is
  refused at its path (`OWNER_MISMATCH`, 400). A key that has the owner in it is whole without it.
- **Foreign keys**: a row of somebody else is a missing one, also where the database checks the key
  itself. Delete rules follow the key, whoever owns the rows.
- **HTTP**: `rowOwner()` of a controller, asked once for a request after the guards; `ALL_OWNERS` for
  the operator. Without the method the app does not start. `/meta` marks the fields `readOnly`.
- **Checked by recordings** of two owners with the same random data in the TypeScript controllers, for
  reads, writes, roles and actions; then as-test and all databases.

## Reading by POST

As atscript-db 0.1.260 has it. For 0.1.5.

- **A query too long for an address** comes as `POST` with `{"q": "…"}` to `/query`, `/pages` and
  `/geo`. The app is asked for the `GET` of the same path during the request, as it is for the actions
  of other tables. So rules for URLs, interceptors, roles and overridden methods count, and there is no
  second way to the rows that could miss a check.
- **The endpoints are not annotated** but added once all others are known: Spring MVC refuses to start
  an app with two at one path, and one of the app stays. `/meta` says `readsByPost` only where all of
  them are ours.
- **The OpenAPI document leaves them out**: they do what the `GET` does.
- **Limits** on conditions and values of a query count for each way.

## Limits of `$inc`, `$dec` and `$mul`

As atscript-db 0.1.262 has them. For 0.1.5.

- **The range is in the `WHERE` of the `UPDATE`**, turned around for the stored number (`OpLimits`): no
  lock and no read before it. Only when no row was changed is the row read, to tell a missing one, a
  stale version and a limit apart.
- **`updateMany` looks first whether a row would leave the limits**, in a transaction, and writes with
  the range in its filter all the same.
- **The error has the limit and not the result**: who may write a field may not be allowed to read it.
  For the same reason clients cannot use the operators at all on a field with a limit that is hidden
  from them (`WriteRules.reads`). A role needs the right to read it in one of `query`, `pages`, `getOne`,
  `getOneComposite`, as in aooth.
