---
outline: deep
description: "Roles for common cases in a Spring Boot app with Atscript: read only, own team, own rows, hidden fields, single buttons, everything but one."
---

# Roles by Example

Roles to copy, each for one common case. All are about this table of tickets:

```atscript
@db.table 'tickets'
export interface Ticket {
    @meta.id
    @db.default.increment
    id: number.int
    title: string
    @db.default 'open'
    status: 'open' | 'done'
    teamId: number.int
    authorId: string
    internalNote?: string
}
```

The app knows this about a user:

```java
record Staff(String id, long teamId) {}
```

The roles go into the bean of the [setup](/access/), and need these imports:

```java
import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Role;   // Spring has a Role and a Scope too
import dev.atscript.arbac.Scope;

@Bean
Arbac<Staff> arbac() {
  return Arbac.of(auditor(), member(), admin());
}
```

## Read everything, change nothing

```java
Role.<Staff>named("auditor").use(Access.<Staff>to("Ticket").read())
```

Any write is answered with 403, and `/meta` offers none.

## Only the own team, and only own rows to change

```java
Role.<Staff>named("member")
    .use(Access.<Staff>to("Ticket")
        .scope(user -> Scope.where(Map.of("teamId", user.teamId())))
        .read()
        .write(user -> Scope.ALL.set("teamId", user.teamId()).set("authorId", user.id()), Access.Op.INSERT)
        .write(user -> Scope.where(Map.of("authorId", user.id())).writes("title"), Access.Op.UPDATE))
```

For Ann of team 1:

| Request | Answer |
| --- | --- |
| `GET /query` | the tickets of team 1 |
| `POST {"title": "New", "teamId": 2}` | 201, stored with team 1 and Ann as the author |
| `PATCH {"id": 1, "title": "Old printer", "status": "done"}`, her own | 200, and only the title changes: `writes` names no other field |
| `PATCH {"id": 2, "title": "Front door"}`, of someone else in the team | 404 |
| `DELETE /1` | 403 |

`scope` counts for all parts of this `Access`; a scope inside `read` or `write` narrows it further.

## Hide a field

```java
Role.<Staff>named("helper")
    .use(Access.<Staff>to("Ticket").read(user -> Scope.ALL.without("internalNote")))
```

The rows come without `internalNote`, `/meta` does not name it, and a filter by it is refused. To name the fields that are shown instead, use `only`:

```java
Role.<Staff>named("guest")
    .use(Access.<Staff>to("Ticket")
        .read(user -> Scope.where(Map.of("status", "open")).only("title", "status")))
```

This role sees open tickets, as `{"id": 1, "title": "Printer", "status": "open"}`. The id always comes along.

## A button, but no form

```java
Role.<Staff>named("closer").use(Access.<Staff>to("Ticket").read().actions("close"))
```

The user can run the [action](/tables/actions) `close`, which sets the status, but cannot change a ticket in any other way.

## Hide a field of a related row

```java
Role.<Staff>named("sales")
    .use(Access.<Staff>to("Order")
        .read(user -> Scope.ALL.related("customer", Scope.ALL.without("email"))))
```

Orders come with their customer, without the address. `/api/customers` itself is closed to this role: 403.

## Everything but one thing

```java
Role.<Staff>named("keeper").allow("Ticket", "*").deny("Ticket", "remove")
```

`deny` wins, whatever the other roles of the user allow.

## Everything

```java
Role.<Staff>named("admin").allow("**", "**")
```

This includes your own endpoints with [`@ArbacResource`](/access/endpoints).

## Several roles

A user may do what any of their roles allows. Someone who is `guest` and `member` sees the tickets of their team, and the open ones of other teams.

::: warning Rows and fields add up separately
`guest` shows two fields only, but `member` shows all. Together, the user sees all fields of all these rows, also the internal notes of other teams. If that is too much, do not give both roles to one user.
:::

## See also

- [Roles and scopes in detail](/access/roles)
- [Protect your own endpoints](/access/endpoints)
