# roles (access control with `atscript-arbac-spring-boot-starter`)

With this starter nothing is allowed until a role allows it: tables, lists, actions, `/meta`. It needs one `Arbac` bean, and to know who asks.

```java
import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Role;    // not the ones of Spring
import dev.atscript.arbac.Scope;

@Bean
Arbac<Staff> arbac() {
  return Arbac.of(
      Role.<Staff>named("admin").allow("**", "**"),
      Role.<Staff>named("agent")
          .use(Access.<Staff>to("Ticket")
              .scope(user -> Scope.where(Map.of("teamId", user.teamId())))
              .read(user -> Scope.ALL.without("internalNote"))
              .write(user -> Scope.ALL.set("teamId", user.teamId()).set("authorId", user.id()), Access.Op.INSERT)
              .write(user -> Scope.where(Map.of("authorId", user.id())).writes("title", "status"), Access.Op.UPDATE)
              .actions("close"))
          .allow("reports", "export"));
}

@Bean
CurrentSubject<Staff> currentSubject(Database database) {
  return CurrentSubject.in(new UserTable<>(Staff.TYPE, database));
}
```

## Who asks

| Users | Declare |
| --- | --- |
| in a table | `CurrentSubject.in(new UserTable<>(Staff.TYPE, database))` |
| only in Spring Security (OpenID Connect, LDAP) | nothing: authorities `ROLE_x` are the roles, the type is `Arbac<Authentication>` |
| elsewhere | a `CurrentSubject<A>` that returns a `Subject<A>`, null for nobody |

In the model of the users `@arbac.role` is on the field with the roles (a text, a list of texts, or a `@db.rel.from` relation), `@arbac.userId` on the field with the name Spring Security has for a user, else the key counts. Plugin: `@aooth/arbac-moost/plugin`.

## CSRF

Spring Security refuses every write without a CSRF token (401 or 403 with an empty body), and Atscript tables and forms send none. The auth starter takes care of it. Otherwise, also without roles:

```java
// a page of another site can send a form, never JSON (unless CORS lets it in)
http.csrf(csrf -> csrf.requireCsrfProtectionMatcher(request ->
    request.getMethod().equals("POST")
        && (request.getContentType() == null || !request.getContentType().startsWith("application/json"))));
```

## What a scope says

| Method | Limits |
| --- | --- |
| `Scope.where(filter)`, `.and(filter)` | the rows; nothing can be stored outside either, unless `.check(filter)` or `.unchecked()` |
| `.only(fields)`, `.without(fields)` | the fields there are |
| `.writes(fields)`, `.set(field, value)` | the fields a client may write; a value the server gives |
| `.related(relation, scope)` | the rows a relation leads to |
| `.nestedWrites(relations)` | related rows inside a write |
| `.checkRefs()` | no references to rows the user cannot read |
| `.refuse("groupBy")`, `.loads(relations)`, `.groupsBy(fields)` | queries |

## Your own endpoints

```java
@RestController
@ArbacResource("Ticket")
class ArchiveController {
  @PostMapping("/archive")
  @ArbacAction("archive")                        // without it: the name of the method
  void archive(Grant grant) {
    access.rows(tickets, grant).updateMany(Map.of("status", "done"), Map.of("archived", true));
  }
}
```

`access` is the bean `CurrentAccess<Staff>`: `allows(resource, action)`, `require(…)` (the grant or 403), `grant(…)` (or null), `subject()`.

## Rules

| # | Rule |
| --- | --- |
| 1 | **A controller that serves no table is not under the roles** until it has `@ArbacResource` or `@ArbacAction`. |
| 2 | In a table controller all endpoints are, also your own. The resource is the name of the model, the action that of `@AtAction`, else of the method. `Access` names only those of the table: add `.allow("Ticket", "statistics")`, or put `@ArbacAction("query")` on the method. |
| 3 | A name in a role is text: a wrong one compiles and allows nothing (403). A role a user has and the app does not is only a warning in the log. |
| 4 | Within one `Access` the first part that names an operation counts: `.write()` and then `.write(scope, Access.Op.UPDATE)` leaves UPDATE without the scope. |
| 5 | `.scope(…)` counts for the whole `Access`, and there is one at most. |
| 6 | Several roles add up, rows and fields apart: one role with few fields of all rows and one with all fields of some rows give all fields of all rows. |
| 7 | `deny` wins over all roles. |
| 8 | Fields not named in `.writes` are left out in silence: the client gets a 200. |
| 9 | Hiding `authorId` does not hide `author`: name both. Never `.without("author.salary")`, which makes every request a 500, but `.related("author", Scope.ALL.without("salary"))`. |
| 10 | A misspelled field in `.without` hides nothing. The log warns once: look there. |
| 11 | Without `.related` a relation shows what the user may read of the other table, and does not exist without a right to it. |
| 12 | Related rows inside a write need `.nestedWrites("books")`, and each further step its own name (`"books.editor"`); else 403 `ARBAC_NESTED_WRITE_NOT_ALLOWED`. |
| 13 | A role that writes and may not read needs `Access.Op.META` in `write`, or its form has no fields. |
| 14 | `Grant.set()` is not applied by `access.rows`: put these values in yourself. Neither are hidden fields. |
| 15 | `rules()`, `writeRules()`, `actionRules()` in a controller stop the app. |
| 16 | A saved preset needs a right too: `.allow("TablePreset", "*")`. |
| 17 | Give the field with `@arbac.userId` a unique index: two rows for one name are an error. |
| 18 | `new UserTable<>(…).keeping(Duration.ofSeconds(10))` keeps users: call `changed(name)` after a change. Other servers learn it when the time is over. |
| 19 | `/v3/api-docs` describes all tables to whoever may open it. |
| 20 | `$inc`, `$dec`, `$mul` on a field with a limit (`@expect.max` …) need the right to **read** it too, or it is a 400 `FIELD_OP_UNREADABLE`. |

## When it fails

| | |
| --- | --- |
| 401 `ARBAC_NOT_AUTHORIZED` | nobody is signed in |
| 403 `ARBAC_INSUFFICIENT_PRIVILEGES` | no role allows it: `resource` and `action` are in the answer |
| 401 or 403 with an empty body, only for writes | [CSRF](#csrf) |
| 403 for a user in the table | the name of Spring Security is not in the field looked at, or no field has `@arbac.role` |
| 500 | the reason is in the log: rule 9, or `CurrentSubject` threw |
| the app does not start, "several endpoints called" | two methods of one name with different annotations: `@ArbacAction` on one |

See also: roles to copy https://java.atscript.dev/access/examples, details https://java.atscript.dev/access/roles, OpenID Connect https://java.atscript.dev/access/sign-in
