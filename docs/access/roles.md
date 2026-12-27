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
| `.writes(fields)` | the fields that can be written, `"address.city"` for one inside an object; others a client sends are left out |
| `.set(field, value)` | a value the server gives to written rows |
| `.related(relation, scope)` | the rows a relation leads to |
| `.nestedWrites(relations)` | the relations through which rows can be written inside a row |
| `.checkRefs()`, `.checkRefs(fields)` | references to rows the user may not read are refused |
| `.refuse("groupBy", "search")` | these controls of a query are refused, named without the `$` |
| `.loads(relations)`, `.groupsBy(fields)` | only these relations can be loaded, only these fields can be grouped by |

- A hidden field does not exist for the user: not in rows, `/meta`, filters or sorting.
- Hiding a foreign key (`authorId`) does not hide the relation (`author`), and the related row tells the same. To keep it from someone, hide both.
- With `.only`, related rows carry their id where it is named, where the request asks for it, or where it is what they are joined by.
- `.without("author.salary")` is refused where `author` is a relation: every request that asks this role gets a 500, and the log says what to write. Hide the field with `.related("author", Scope.ALL.without("salary"))`, or where the role reads the other table.
- A field the table does not have hides nothing. The log warns of it once.
- `.loads("books")` counts for filters as well. A filter that goes on to the author of a book needs `"books.author"` too.
- Without `.related`, a relation shows what the user may read of the other table. Without a right to read that one, the relation does not exist.

### What a write changes

A write never changes a field the user may not write:

- **POST and PATCH** leave out what `.writes` does not name. So does a PATCH with an object that `.writes` names only in part, unless the model has `@db.patch.strategy 'merge'` on it: a patch replaces other objects whole.
- **PUT** keeps those fields as they are stored. Of an object that `.writes` names in part (`"address.city"`), the other fields stay. If the client leaves the object out or sends null, the whole object stays; an empty object `{}` clears the fields it may write.
- A PUT of several rows is refused with 400 `ARBAC_MIXED_REPLACE` if `.set` puts a value into an object that some rows leave out, while others send it without a field the user may write. Send them in separate requests.

### Counting a field the role cannot read {#count}

A clerk may write `margin` and not see it. If the model has `@expect.max 100` there, `{"id": 1, "margin": {"$inc": 5}}` would be refused or not, depending on the stored number. So [`$inc`, `$dec` and `$mul`](/tables/requests#count) on a field with a limit need a role that may **read** the field too. Otherwise the answer is always a 400 `FIELD_OP_UNREADABLE`. A plain number can be written.

### Rows inside rows

Rows written inside another row follow the scope of the outer one alone. They are refused with 403 `ARBAC_NESTED_WRITE_NOT_ALLOWED` unless `.nestedWrites` names the relation:

```java
Scope.ALL
    .writes("name", "address.city")
    .nestedWrites("books", "books.editor");
```

- Each step needs a name of its own: with `"books"` alone, a book can be written inside an author, but not an editor inside that book.
- `.writes` need not name the relation. If it names a part of one (`"author.name"`), POST and PATCH write that part, and PUT refuses such rows.
- A PUT that carries a list removes the related rows it leaves out.
- POST and PUT refuse the row this one refers to if the user may not write the field it refers by (`authorId`), or if `.set` gives that field a value.
- `.checkRefs`, `.check` and the filter also apply to a reference that a nested row sets.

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

- [Roles by example](/access/examples)
- [Setup of access control](/access/)
- [Actions](/tables/actions)
