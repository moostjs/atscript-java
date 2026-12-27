---
description: "Let the browser show rows of a Spring Boot app without a network: mark the tables whose rows may be kept on the device, and say who is signed in."
---

# Rows Without a Network

On a train or in a cellar the browser can still show rows: those the user has seen before, or a whole small table. You say in the model which tables may be kept, the [table controller](/tables/controllers) tells the browser, and `@atscript/db-client` keeps them. Changes always need the network.

## Mark the tables

```atscript
@db.table 'orders'
@db.http.offline
export interface Order {
    @meta.id
    id: number.int
    status: string
}

@db.table 'countries'
@db.http.offline 'all'
export interface Country {
    @meta.id
    code: string
    name: string
}
```

| Annotation | The browser keeps |
| --- | --- |
| none | nothing |
| `@db.http.offline` | the answers the user has seen |
| `@db.http.offline 'all'` | the whole table, up to 5,000 rows, and can search, filter and sort in it |

The controllers stay as they are. It works the same for views and for [fixed lists](/tables/controllers#atlistcontroller-for-fixed-lists).

- **The rows lie on the device unencrypted.** Mark no table that must not be read on a shared computer. A table with `@db.encrypted` fields cannot have the annotation: the build fails.
- **Only what this user may read is kept**, also with [roles](/access/) and [rules](/access/rules).
- Rows with related ones (`$with`) are kept only if each table in the answer has the annotation, also the one between two tables.
- What `decorateRows` adds to a row is kept with it.

## Keep them in the browser

```ts
import { Client } from '@atscript/db-client'
import { createOfflineStore } from '@atscript/db-client/offline'

export const offline = createOfflineStore()
const orders = new Client('/api/orders', { offline })

await offline.setUser(user.id) // after sign-in
await offline.setUser(null)    // at sign-out: deletes the rows
```

If the app renews its session with `createAuthedFetch()` of `@aooth/auth/client`, throw in `onRefreshError`. Otherwise a refresh that fails for a moment looks like the end of the session, and the browser deletes all rows. There is a [complete example](https://aooth.moost.org/auth/client#offline).

What works without a network, how old the rows can be and what deletes them is described with the client: [Work Offline](https://db.atscript.dev/http/offline).

## Name the user on the server

The browser app says who is signed in. As a second lock, the server can say with each answer whom the rows are for. With the [roles starter](/access/) this is done: the server names the user by their id, so give `setUser()` the same id. Without it, or to name more than the user, declare one bean. It counts for all tables and lists of the app:

```java
@Bean
OfflineOwner offlineOwner() {
  return () -> {
    Authentication user = SecurityContextHolder.getContext().getAuthentication();
    return user == null ? null : user.getName();
  };
}
```

The browser gets a hash, not the name. If it gets rows for somebody else than those it has, it deletes these and keeps nothing until the next `setUser()`.

Return all that decides which rows somebody sees. Where the customers of your app [share its tables](/tables/owners), put the customer into it: `tenant + ":" + user`. If you add a number that you raise when you take rights away from a user, the rows on their devices are deleted at the next request.

## An API at another address

A browser hides the headers of another domain from the app, which then keeps nothing. Name them in the CORS settings of Spring:

```java
cors.setExposedHeaders(List.of("ETag", "Atscript-Offline", "Atscript-Offline-Owner"));
```

## See also

- [Work Offline](https://db.atscript.dev/http/offline): the client in detail
- [Rows of Many Customers](/tables/owners)
