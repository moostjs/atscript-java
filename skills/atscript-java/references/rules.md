# rules (permissions by hand)

For an app without the roles starter. With it, a table controller that overrides `rules()`, `writeRules()` or `actionRules()` stops the app at the start: use [roles.md](roles.md).

Three interfaces in `dev.atscript.db`; what you do not override allows everything. The controller makes them for each request:

```java
private static Member me() {
  return (Member) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
}

@Override
protected ReadRules rules() {
  Member me = me();
  return new ReadRules() {
    @Override public Map<String, Object> scope() { return Map.of("teamId", me.teamId()); }
    @Override public boolean visible(String path) { return me.leads() || !path.equals("internalNote"); }
    @Override public String controls(QueryKind kind, Map<String, Object> controls) {
      if (kind == QueryKind.QUERY) {
        controls.merge("$limit", 100L, (asked, most) -> Math.min(((Number) asked).longValue(), 100L));
      }
      return null;                     // a text refuses the query with 400
    }
  };
}

@Override
protected WriteRules writeRules() {
  Member me = me();
  return new WriteRules() {
    @Override public void allow(WriteAction action) {
      if (!writable().contains(action)) throw new AccessDeniedException("Not for you");
    }
    @Override public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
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

@Override
protected Set<WriteAction> writable() {   // what /meta offers
  return EnumSet.of(WriteAction.INSERT, WriteAction.UPDATE);
}

@Override
protected ActionRules actionRules() {
  Member me = me();
  return new ActionRules() {
    @Override public Map<String, Object> scope(String action) {
      return me.leads() ? null : Map.of("authorId", me.id());
    }
  };
}
```

## Rules

| # | Rule |
| --- | --- |
| 1 | `scope()` limits what is read, changed and removed, **not what is stored**. Set the field in `incoming`, or check with `check()`: `written.matching(Map.of("teamId", id)) != written.rows().size()` → throw. |
| 2 | `writable()` only tells `/meta`. It refuses nothing: that is `allow(action)`. Override both. |
| 3 | `PUT` sets what `incoming` took out to its default or null. Name such fields in `kept()`, or do not allow `REPLACE`. |
| 4 | A hidden field answers as one that does not exist (400 `UNKNOWN_FIELD`), also in filters and writes. |
| 5 | Related rows are asked for by path: `visible("team.name")`, `scope("tasks")`. Hiding `authorId` does not hide the relation `author`. |
| 6 | The controller of the related table is not asked, for reading with `$with` or for nested writes (`@db.depth.limit`). Repeat its limits here. |
| 7 | Cap `$limit` for `QueryKind.QUERY`, `$size` for `PAGES`, both for `GEO`. `RELATED` is what `$with` asks of a relation, `NESTED` the inner level of `$from`. |
| 8 | `ActionRules.allows(name)` hides the action and refuses it with 403; `scope(name)` limits its rows, on top of `rules().scope()`. |
| 9 | Read the user in `rules()` and keep it in a variable, as above. Do not keep it in a field: the controller is shared by all requests. |
| 10 | `$inc`, `$dec`, `$mul` on a field that has a limit and that the user cannot read is a 400 `FIELD_OP_UNREADABLE`. `WriteRules.reads(path, rules)` decides, by default as `rules().visible(path)`. |
| 11 | `Rows` and endpoints of your own ask none of this. |
| 11 | Writes refused with an empty body: it is Spring Security, [CSRF](roles.md#csrf). |

One bean of type `TableGuard` can decide for all controllers instead; the roles starter is one. A list controller has `rules()` only.

See also: https://java.atscript.dev/access/rules
