---
outline: deep
---

# Rules Written by Hand

Rules decide per request what the signed-in user may read, write and run on a table served by `AtTableController`. They are three small interfaces whose defaults allow everything; the controller returns its own from `rules()`, `writeRules()` and `actionRules()`.

## ReadRules: visible fields and rows

```java
@Override
protected ReadRules rules() {
  String country = currentUser().country();
  return new ReadRules() {
    @Override
    public boolean visible(String path) {
      return !path.equals("email");
    }

    @Override
    public Map<String, Object> scope() {
      return Map.of("address.country", country);
    }
  };
}
```

- A field that is not `visible` does not exist for the request: it is left out of rows and of `/meta`, and a filter or a write that names it is refused like an unknown field. Fields of related rows are asked for as `team.name`.
- `scope()` is a condition for every read, by id too. Rows outside it cannot be changed or removed either.
- `scope("tasks")` does the same for the related rows of a relation.

## Rules for the controls of a query

`ReadRules.controls` looks at the `$` controls of a request before they are used. Return a text to refuse the request with 400, or null. It may also put in another `$limit`, or `$size` for `/pages`:

```java
@Override
public String controls(QueryKind kind, Map<String, Object> controls) {
  if (controls.containsKey("$having")) {
    return "$having is not for your role";
  }
  if (kind == QueryKind.QUERY) {
    controls.merge("$limit", 100L, (asked, most) -> Math.min(((Number) asked).longValue(), 100L));
  }
  return null;
}
```

`kind` is `QUERY`, `PAGES`, `ONE`, `GEO` or `NESTED`. The query that names the rows of an action is a `QUERY` too. For totals of totals (`$from`) it is called for the outer level, and as `NESTED` for the inner one.

`nestedTotals()` returning false switches `$from` off: such a query is answered with 400 `AGG_NESTED_NOT_SUPPORTED`, and `/meta` does not offer it.

## WriteRules: refusing and changing writes

- `allow(action)` runs first; throw an exception such as Spring Security's `AccessDeniedException` to refuse.
- `incoming(action, row)` sees each row or patch before validation. It may set fields the client may not, for example the owner.
- `kept()` names the fields a PUT leaves as they are stored: `"salary"`, or `"address.zip"` for one inside an object. Without it, a PUT sets what `incoming` took out to its default or to null.
- `check()` returns a check of the stored rows inside the transaction, which is taken back when it throws:

```java
return written -> {
  if (written.matching(Map.of("teamId", teamId)) != written.rows().size()) {
    throw new AccessDeniedException("Not your team's row");
  }
};
```

A read `scope()` does not limit which rows can be **stored**: use `check()` for that. Override `writable()` as well, so `/meta` offers only the writes the user has.

## ActionRules: which actions on which rows

`allows(name)` says whether the action exists for the request: if not, `/meta` does not list it and running it is refused with 403. `scope(name)` limits an action to rows that meet a condition, in addition to `scope()` of the read rules: it is not offered on other rows, and running it on one is answered as if there were no such row.

## With Spring Security

Rules read the user from `SecurityContextHolder`. `@PreAuthorize` works on action methods. Paths are secured in the `SecurityFilterChain` like any others.

Rules for all tables at once, by role, do not have to be written by hand: [role-based access control](/access/) makes them from roles and scopes. Another source of permissions can decide for all controllers in the same way, with one bean of type `TableGuard`.

## See also

- [Table controllers](/tables/controllers)
- [Actions](/tables/actions)
