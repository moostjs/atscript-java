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

`kind` is `QUERY`, `PAGES`, `ONE`, `GEO`, `RELATED` (what `$with` says of a relation) or `NESTED`. The query that names the rows of an action is a `QUERY` too. For totals of totals (`$from`) it is called for the outer level, and as `NESTED` for the inner one.

`nestedTotals()` returning false switches `$from` off: such a query is answered with 400 `AGG_NESTED_NOT_SUPPORTED`, and `/meta` does not offer it.

## WriteRules: refusing and changing writes

- `allow(action)` runs first; throw an exception such as Spring Security's `AccessDeniedException` to refuse.
- `incoming(action, row)` sees each row or patch before validation. It may set fields the client may not, for example the owner.
- `kept()` names the fields a PUT leaves as they are stored: `"salary"`, or `"address.zip"` for one inside an object. Without it, a PUT sets what `incoming` took out to its default or to null.
- `reads(path, rules)` says whether the user may read a field that a patch [counts up or down](/tables/requests#count) and that has a limit. By default it asks your `ReadRules`. Override it only if `rules()` answers differently while somebody writes.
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

## Example: tickets of a team

Everyone sees the tickets of their own team and writes new ones. Only who leads the team sees the internal note and removes tickets. The others close only their own.

The classes are in `dev.atscript.db`. What each request sees:

```java
private static Member me() {
  return (Member) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
}

/** The rows of the own team. Only who leads it sees the internal note. */
@Override
protected ReadRules rules() {
  Member me = me();
  return new ReadRules() {
    @Override
    public Map<String, Object> scope() {
      return Map.of("teamId", me.teamId());
    }

    @Override
    public boolean visible(String path) {
      return me.leads() || !path.equals("internalNote");
    }
  };
}
```

What it may write:

```java
/** New rows are of the user and their team. Only who leads it removes rows, and nobody replaces them. */
@Override
protected WriteRules writeRules() {
  Member me = me();
  return new WriteRules() {
    @Override
    public void allow(WriteAction action) {
      if (!writable().contains(action)) {
        throw new AccessDeniedException("Not for you");
      }
    }

    @Override
    public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
      row.remove("authorId");
      row.remove("teamId");
      if (action == WriteAction.INSERT) {
        row.put("authorId", me.id());
        row.put("teamId", me.teamId());
      }
      return row;
    }
  };
}
```

What `/meta` offers, and which rows an action is for:

```java
/** What /meta offers. */
@Override
protected Set<WriteAction> writable() {
  return me().leads()
      ? EnumSet.of(WriteAction.INSERT, WriteAction.UPDATE, WriteAction.REMOVE)
      : EnumSet.of(WriteAction.INSERT, WriteAction.UPDATE);
}

/** Who does not lead the team closes only their own tickets. */
@Override
protected ActionRules actionRules() {
  Member me = me();
  return new ActionRules() {
    @Override
    public Map<String, Object> scope(String action) {
      return me.leads() ? null : Map.of("authorId", me.id());
    }
  };
}
```

`Member` is what the security of the app knows about the user. What Bob gets, who is in team 1 and does not lead it:

| Request | Answer |
| --- | --- |
| `GET /query` | the tickets of team 1, without `internalNote` |
| `GET /one/3`, a ticket of team 2 | 404 |
| `GET /query?internalNote=x` | 400 `UNKNOWN_FIELD` |
| `POST {"title": "Door", "teamId": 7}` | 201, stored with team 1 and Bob as the author |
| `PATCH {"id": 3, "title": "x"}` | 200 `{"matchedCount": 0, "modifiedCount": 0}`: for him there is no ticket 3 |
| `DELETE /2` | 403 |
| the action `close` on a ticket of someone else | 404 |

## With Spring Security

Rules read the user from `SecurityContextHolder`. `@PreAuthorize` works on action methods. Paths are secured in the `SecurityFilterChain` like any others, and it has to [let the tables write](/access/#let-the-tables-write).

Rules for all tables at once, by role, do not have to be written by hand: [role-based access control](/access/) makes them from roles and scopes. Another source of permissions can decide for all controllers in the same way, with one bean of type `TableGuard`.

## See also

- [Table controllers](/tables/controllers)
- [Actions](/tables/actions)
