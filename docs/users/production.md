---
outline: deep
---

# Before Going Live

What an app has to look after itself when its users sign in with the [auth starter](/users/).

## Checklist

1. **HTTPS.** The cookies are sent over nothing else (`atscript.auth.cookie.secure`). Chrome and Firefox make an exception for `localhost`; for Safari set it to `false` while you develop.
2. **Limit requests.** Passwords, codes and messages are counted per account and address. A limit for each client belongs in the gateway or proxy: a limit of 30 requests a minute for `/auth/trigger` is a good start.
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

## Transactions

`login`, `changePassword`, `reauthenticate` and `verifyTotp` of `Users` refuse to run in a transaction. If one is rolled back, the count of wrong tries would go with it.

## One table for Java and TypeScript

A Java server and one with `@aooth/auth-moost` can share the tables of users and sessions, and users stay signed in at both. The one with TypeScript needs `tokens: { hashAtRest: true }`; until all its sessions are over, use `Sessions…keys(Keys.MIGRATING)`.

Some things are stricter in Java:

| | Java | `@aooth/auth-moost` 0.2.75 |
| --- | --- | --- |
| A trusted browser when `stepUp` has a reason | a factor is asked for | is enough |
| Removing the last factor that is needed, in two windows | refused in the second | possible |
| A user at their session limit, with `refuses` | may go on once another session has ended | starts anew |
| Changing a password or factor after someone else has signed in | 403 | goes on for the first user |
| The token of a form after a code or password was right | a new one; a copy of the old one is worth nothing | stays the same |
| Adding the first second factor | needs the password | needs the session |
| A second factor that is required, for who has just signed up | is set up first | is asked for the next time |
| A new account that is locked, or gets another password, before the sign-up or the invitation is finished | the user has to sign in | is signed in |
| Inviting others | off until `mayInvite` | for every signed-in user, without roles |
| Tries with a wrong password | counted for every name, so a lock tells nobody which exist | counted by name only for those that do not |
| A link after the address of the user has changed | is good no more | is good until its time is over |
| Checking a password in a transaction | refused | possible |

## See also

- [Workflow states](/workflows/states)
- [Roles](/access/)
