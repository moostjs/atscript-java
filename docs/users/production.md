---
outline: deep
---

# Before Going Live

What an app has to look after itself when its users sign in with the [auth starter](/users/).

## Checklist

1. **HTTPS.** The cookies are sent over nothing else (`atscript.auth.cookie.secure`). Chrome and Firefox make an exception for `localhost`; for Safari set it to `false` while you develop.
2. **Limit requests.** Passwords, codes and messages are counted per account and address; all IPv6 addresses of one /64 count as one. A limit for each client belongs in the gateway or proxy: a limit of 30 requests a minute for `/auth/trigger` is a good start.
3. **The address of the client.** Behind a proxy set `server.forward-headers-strategy: native`, and have the proxy replace the header `X-Forwarded-For`. Otherwise all users share one address and its limits.
   What counts for one address of a user can still be used up by someone with many addresses of their own: then the user gets no code or link for up to an hour.
4. **Several servers.** Codes, links and tries are counted in the memory of each server. With more than one, declare a bean of type `Counters` that counts for all, as in Redis.
5. **Remove what is over**, now and then:

```java
@Scheduled(cron = "0 0 4 * * *")
void clean() {
  tableSessions.removeOver();
  tableStates.removeOver(Duration.ofDays(1));
}
```

These are the `TableSessions` and `TableStates` of the [setup](/users/): make them beans of their own for this.

## Forged requests

There is no token against them, as the starter needs none: its cookies are `SameSite=Lax`, a request that changes something and comes from another site counts as nobody's, and its endpoints take only JSON.

::: warning
An endpoint **of the app** that takes an HTML form is open to pages on other subdomains of the same site. Take JSON there, or check the header `Origin`.
:::

## Bodies that come in late

A client can send the headers of a request and keep the body back for minutes. If the body took longer than a second, the starters look up the session, the authorities and the [roles](/access/) again when it is in, before your endpoint is called. A right that was taken away meanwhile is gone.

- This holds for JSON, forms, uploaded files and `HttpEntity`. The body of such a request is held in memory before the endpoint is called, so let your gateway or proxy limit its size.
- An endpoint that reads the body itself, from an `InputStream` or the `HttpServletRequest`, gets it as it arrives, and nobody asks again. With roles it can do so: `access.refresh()`, then `access.require(resource, action)`, before it keeps the result.
- Someone signed in by other means than the auth starter is not looked up again, but what your `CurrentSubject` reads is. If your app finds out something about the user before the body is read, and keeps it for the request, declare a bean of type `LateBodyCheck`.

## Transactions

`login`, `changePassword`, `reauthenticate` and `verifyTotp` of `Users` refuse to run in a transaction. If one is rolled back, the count of wrong tries would go with it.

## One table for Java and TypeScript

A Java server and one with `@aooth/auth-moost` can share the tables of users and sessions, and users stay signed in at both. The one with TypeScript needs `tokens: { hashAtRest: true }`; until all its sessions are over, use `Sessions…keys(Keys.MIGRATING)`.

One thing is stricter in Java: `login` and the other methods named above refuse to run in a transaction.

## See also

- [Workflow states](/workflows/states)
- [Roles](/access/)
