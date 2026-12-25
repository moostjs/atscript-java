---
outline: deep
description: "Role-based access control (ARBAC) for Spring Boot: roles decide about tables, actions and your own endpoints."
---

# Roles (ARBAC)

Role-based access control (ARBAC) for a Spring Boot app: add the starter `dev.atscript:atscript-arbac-spring-boot-starter`, declare the roles as one bean, and every table, list and action answers only what the signed-in user's roles allow. `/meta` tells the same, so the Atscript UI shows only the fields, buttons and filters a user has.

With the starter present nothing is allowed until a role allows it. The app does not start without roles, or when it cannot know who is signed in.

## The roles bean

```java
@Bean
Arbac<Staff> arbac() {
  return Arbac.of(
      Role.<Staff>named("admin").use(Access.<Staff>to("Ticket").read().write().actions("close", "purge")),
      Role.<Staff>named("agent")
          .use(Access.<Staff>to("Ticket")
              .scope(user -> Scope.where(Map.of("teamId", user.teamId())))
              .read()
              .write(Access.Op.INSERT, Access.Op.UPDATE)
              .actions("close"))
          .allow("reports", "export"));
}
```

The type parameter is what the app knows about a user. What a role and a scope can say is in [Roles and scopes](/access/roles).

## Who is signed in

| Users are | Declare |
| --- | --- |
| known to Spring Security ([OpenID Connect](/access/sign-in), LDAP, …) | nothing: authorities `ROLE_x` are the roles, and `Authentication` is what is known about the user (`Arbac<Authentication>`) |
| in a table of the app | `CurrentSubject.in(new UserTable<>(Staff.TYPE, database))` |
| anything else | a `CurrentSubject<A>` that returns a `Subject<A>`, or null for nobody |

```java
@Bean
CurrentSubject<Staff> currentSubject(Database database) {
  return CurrentSubject.in(new UserTable<>(Staff.TYPE, database));
}
```

Such a table is found by the name Spring Security has for the user. Its model says where the roles are:

```atscript
@db.table 'staff'
export interface Staff {
    @meta.id
    id: number.int
    @arbac.userId
    @db.index.unique
    email: string
    @arbac.role
    roles: string[]
    teamId: number.int
}
```

- `@arbac.userId` is the field with the user's name. Without it that is the preferred id of the table, or its primary key.
- Two rows for one user name are an error, not a choice: give that field a unique index.
- `@arbac.role` is on a text, on a list of texts, or on a `@db.rel.from` relation to a table with one row for each role.
- The annotations come from `@aooth/arbac-moost/plugin`: add `arbacPlugin()` to the plugins of `atscript.config`.
- The user is read once per request, and again if [its body came in late](/users/production#bodies-that-come-in-late). `new UserTable<>(…).keeping(Duration.ofSeconds(10))` keeps users for that time; call `changed(name)` after changing one.

A request from nobody is answered with 401 `ARBAC_NOT_AUTHORIZED`, one that no role allows with 403 `ARBAC_INSUFFICIENT_PRIVILEGES`. A `CurrentSubject` of your own returns `null` for a user who is not there any more: that is the 401 too. With a `UserTable`, someone who is signed in and has no row there has no roles, which is the 403. What it throws, as when the database is down, is a 500, and the reason is only in the log of the app.

## Let the tables write

Spring Security refuses every POST, PUT, PATCH and DELETE without a CSRF token, and the Atscript tables and forms send none. With the [auth starter](/users/) this is done for you. Otherwise have the check look only at what a page of another site can send, which is a form and never JSON:

```java
http.csrf(csrf -> csrf.requireCsrfProtectionMatcher(request ->
    request.getMethod().equals("POST")
        && (request.getContentType() == null || !request.getContentType().startsWith("application/json"))))
```

- Endpoints of the app that take HTML forms keep their protection this way.
- It holds as long as the CORS settings of the app do not let other sites in. Allow there only sites you trust.

## Which endpoints are governed

- **Controllers of tables and lists** (`AtTableController`, `AtReadOnlyTableController`, `AtListController`): all endpoints, also those the app adds. The resource is the name of the model (`Ticket`), and `@ArbacResource("tickets")` on the class gives another. An action is called as in `@AtAction`, any other method by its own name; `@ArbacAction` gives another name.
- **Other controllers**: only with `@ArbacResource` on the class or a method, or `@ArbacAction` on a method. [Protect your own endpoints](/access/endpoints) has an example.
- `@ArbacPublic` leaves a method out. It has no effect on the endpoints that read and write a table.

Two endpoints of one controller may not share a name when their annotations differ: the app refuses to start and names them. Give one of them an `@ArbacAction`.

When the app calls a method of a table controller itself, from an endpoint of another controller, the right to that method counts (`insert`, `query`, …). From an own endpoint of the same controller the right to that endpoint is enough.

`/v3/api-docs` describes all tables, whatever the roles of who asks. Close it with Spring Security if that is too much.

Everything else stays with Spring Security. A table controller cannot override `rules()`, `writeRules()` or `actionRules()` then: the app refuses to start.

## Grants in the app's own endpoints

A method under the roles can take a `Grant`, and `CurrentAccess` turns it into the rows this user may reach: see [Protect your own endpoints](/access/endpoints#what-the-user-may-do-here-grant).

## See also

- [Roles by example](/access/examples)
- [Protect your own endpoints](/access/endpoints): `@ArbacResource`, `@ArbacAction`
- [Roles and scopes](/access/roles)
- [Table controllers](/tables/controllers)
- [Actions](/tables/actions)
- [Rules written by hand](/access/rules)
