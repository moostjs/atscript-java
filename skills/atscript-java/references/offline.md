# offline (rows kept in the browser)

`@db.http.offline` on a table, view or list: browsers with an offline store may keep the answers they have seen. `@db.http.offline 'all'`: also the whole table, up to 5,000 rows, for queries never asked before. Controllers need no change; writes always need the network.

| # | Rule |
| --- | --- |
| 1 | The rows lie on the device unencrypted. Do not mark tables with data that must not be read on a shared computer. `@db.encrypted` fields and the annotation in one table fail the build. |
| 2 | `'all'` needs `@meta.id`. |
| 3 | An answer with `$with` is kept only if every table in it is marked, the one between two tables too. |
| 4 | Values added by `decorateRows` are kept with the rows. |
| 5 | The browser app has to call `offline.setUser(id)` after sign-in and `await offline.setUser(null)` at sign-out. |
| 6 | With `createAuthedFetch()` of `@aooth/auth/client`: throw in `onRefreshError`, or a refresh that fails for a moment deletes all rows on the device. |
| 7 | One bean `OfflineOwner` names the user on the server, for all tables and lists. The roles starter brings one that gives the user id: declare your own only without roles, or when the id is not all, as with several customers. Return everything that decides which rows somebody sees: `tenant + ":" + user`. Browsers get a hash and delete rows of somebody else. |
| 8 | API on another domain: expose the headers `ETag`, `Atscript-Offline`, `Atscript-Offline-Owner` in the CORS settings, or nothing is kept. |

```java
@Bean
OfflineOwner offlineOwner() {
  return () -> {
    Authentication user = SecurityContextHolder.getContext().getAuthentication();
    return user == null ? null : user.getName();
  };
}
```

`dev.atscript.spring.OfflineOwner`. The store in the browser (`createOfflineStore`, `offlineInfo`): skill `moostjs/atscript-db`.

See also: [owners.md](owners.md), https://java.atscript.dev/tables/offline
