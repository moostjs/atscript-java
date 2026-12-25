---
outline: deep
description: "@ArbacResource, @ArbacAction and @ArbacPublic: which roles may call an endpoint of your own Spring Boot controllers."
---

# Protect Your Own Endpoints

`@ArbacResource` on a class and `@ArbacAction` on a method put any Spring controller under the [roles](/access/) of the app. They mean the same as in `@aooth/arbac-moost` for TypeScript.

```java
import dev.atscript.arbac.spring.ArbacAction;
import dev.atscript.arbac.spring.ArbacPublic;
import dev.atscript.arbac.spring.ArbacResource;

@RestController
@ArbacResource("reports")
class ReportController {
  @PostMapping("/reports/{id}/export")
  @ArbacAction("export")
  void exportReport(@PathVariable long id) { … }

  @GetMapping("/reports")
  List<Report> list() { … }

  @ArbacPublic
  @GetMapping("/reports/help")
  String help() { … }
}
```

The roles allow them by these names, `*` for all actions of a resource:

```java
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Role; // not the one of Spring

@Bean
Arbac<Staff> arbac() {
  return Arbac.of(
      Role.<Staff>named("reader").allow("reports", "list"),
      Role.<Staff>named("analyst").allow("reports", "*"));
}
```

What users get then:

| Request | nobody | `reader` | `analyst` |
| --- | --- | --- | --- |
| `GET /reports` | 401 | 200 | 200 |
| `POST /reports/7/export` | 401 | 403 | 200 |
| `GET /reports/help` | 200 | 200 | 200 |

A request that is refused never reaches the method. (Whether nobody gets as far as `/reports/help` is up to Spring Security.)

| Annotation | On | |
| --- | --- | --- |
| `@ArbacResource("reports")` | a class or a method | the name of the resource. That of the method counts first |
| `@ArbacAction("export")` | a method | the name of the action. Without it that is the name of the method: `list` |
| `@ArbacPublic` | a method | roles are not asked. Spring Security still is |

::: warning
A controller with none of these annotations is not under the roles: only Spring Security decides about it. With `@ArbacAction` alone, the name of the class is the resource (`ReportController`).
:::

## Table controllers

They need no annotation: all their endpoints are under the roles, also those you add. The resource is the name of the model, and an action has the name given in `@AtAction`:

```java
@RestController
@RequestMapping("/tickets")
class TicketController extends AtTableController<Ticket> {
  TicketController(Database database) {
    super(Ticket.TYPE, database);
  }

  @PostMapping("/actions/close")
  @AtAction(value = "close", label = "Close")
  void close(@ActionId long id) { … }          // Ticket, close

  @GetMapping("/statistics")
  Statistics statistics() { … }                // Ticket, statistics

  @GetMapping("/overdue")
  @ArbacAction("query")
  List<Ticket> overdue(Grant grant) { … }      // Ticket, query: who may read the table
}
```

```java
Role.<Staff>named("agent")
    .use(Access.<Staff>to("Ticket").read().actions("close"))
    .allow("Ticket", "statistics")
```

More is in [which endpoints are governed](/access/#which-endpoints-are-governed).

## What the user may do here: `Grant`

A `Grant` is what the roles of this user allow at this endpoint: which rows, which fields, which values. A method under the roles can take it as a parameter, and `CurrentAccess` makes the rows of it that this user may reach:

```java
@RestController
@ArbacResource("Ticket")
class ArchiveController {
  private final CurrentAccess<Staff> access;
  private final Rows<Ticket> tickets;

  ArchiveController(CurrentAccess<Staff> access, Database database) {
    this.access = access;
    this.tickets = Rows.of(Ticket.TYPE, database);
  }

  @PostMapping("/archive")
  @ArbacAction("archive")
  void archive(Grant grant) {
    access.rows(tickets, grant).updateMany(Map.of("status", "done"), Map.of("archived", true));
  }
}
```

- `access.rows(rows, grant)` gives [Rows](/tables/rows) without those outside the grant. A write that would leave it is refused with 403, and one to a row outside with 404.
- Which fields such a write names is up to the app. Values of `Scope.set` are not added: they are in `grant.set()`.

## Ask in your code

| Call | |
| --- | --- |
| `access.allows("reports", "export")` | true or false |
| `access.require("reports", "export")` | the grant, or a 403 |
| `access.grant("reports", "export")` | the grant, or null |
| `access.subject()` | the user |

## See also

- [Roles (ARBAC)](/access/): the setup
- [Roles and scopes in detail](/access/roles)
- [Table controllers](/tables/controllers)
