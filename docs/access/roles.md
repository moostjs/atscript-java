---
outline: deep
---

# Roles and Scopes in Detail

Roles and scopes say what users of a Java app may do: a `Role` allows actions of a resource, and a `Scope` limits how far, by rows, fields, relations and query controls. They mean the same as those of `@aooth/arbac` in TypeScript. How they are put to work is in [the setup guide](/access/).

## Roles

```java
Role<Staff> agent = Role.<Staff>named("agent")
    .allow("reports", "export")
    .use(Access.<Staff>to("Ticket")
        .scope(user -> Scope.where(Map.of("teamId", user.teamId())))
        .read()
        .write(user -> Scope.ALL.writes("title", "status"), Access.Op.UPDATE)
        .actions("close"))
    .deny("Ticket", "purge");
```

- `allow` and `deny` take a resource and an action, both with wildcards: `*` for a part, `**` for everything.
- A user with several roles may do what **any** of them allows: rows of either scope, and a field is hidden only if every role hides it. A `deny` wins over all roles.
- A scope is computed from the user. Null means that the role is not for this user.
- `Access` names the actions of a table: `read()`, `write(…)` with `INSERT`, `UPDATE`, `REPLACE` and `REMOVE`, and `actions(…)`. `Access.Op.META` in `write` lets someone who may not read rows see what a form needs.

## Scopes

| Method | Limits |
| --- | --- |
| `Scope.where(filter)`, `.and(filter)` | the rows there are. Nothing can be stored outside of it either |
| `.check(filter)`, `.unchecked()` | what can be stored, if that is something else |
| `.only(fields)`, `.without(fields)` | the fields there are. The fields that identify a row always are |
| `.writes(fields)` | the fields that can be written; others a client sends are left out |
| `.set(field, value)` | a value the server gives to written rows |
| `.related(relation, scope)` | the rows a relation leads to |
| `.nestedWrites(relations)` | the relations through which rows can be written inside a row |
| `.checkRefs()`, `.checkRefs(fields)` | references to rows the user may not read are refused |
| `.refuse(controls)`, `.loads(relations)`, `.groupsBy(fields)` | what queries may use |

- A hidden field does not exist for the user: not in rows, `/meta`, filters or sorting.
- Hiding a foreign key (`authorId`) does not hide the relation (`author`), and the related row tells the same. To keep it from someone, hide both.
- With `.only`, related rows carry their id where it is named, where the request asks for it, or where it is what they are joined by.
- Without `.related`, a relation shows what the user may read of the other table. Without a right to read that one, the relation does not exist.
- Rows written inside another row follow the scope of the outer one alone. None are allowed unless `nestedWrites` names the relation.

## Actions on rows

- Running an action by ids needs the right to the action, not the right to read the rows.
- Running it on all rows of a query needs the right to read them too. The query may name the fields the user may read, and finds rows that both rights reach.
- An action does not get fields its scope hides, nor does an `@AtRefusal`.
- Actions a view offers with `@AtActionsFrom` are allowed by the table they come from.

## Credentials that may do less than their user

`Subject.narrowed` is for an API key or a session with fewer rights: it can name some of the user's roles, or change what is known about the user. Both the user and the credential have to allow a request, so it can never add a right.

```java
return user.narrowed(new Subject.Narrowing<>(List.of("reader"), null, false));
```

## See also

- [Setup of access control](/access/)
- [Actions](/tables/actions)
