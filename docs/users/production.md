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
4. **Several servers.** Codes, links, tries and used [passkey](/users/passkeys) answers are counted in the memory of each server. With more than one, declare a bean of type `Counters` that counts for all, as in Redis.
5. **Remove sign-ins nobody finished**, now and then:

```java
@Scheduled(cron = "0 0 4 * * *")
void clean() {
  tableStates.removeOver(Duration.ofDays(1));
}
```

These are the `TableStates` of the [setup](/users/): make them a bean of their own for this. Sessions need no job: see below.

## Sessions that are over

`TableSessions` removes rows that have been over for 24 hours by itself: at most 500 with every hundredth new one. A session that is in use stays, however old it is.

To keep the rows longer:

```java
new TableSessions(AppSession.TYPE, database).keepOver(Duration.ofDays(90))
```

- `keepOverForGood()` turns it off. Then call `removeOver()` in a job of your own.
- Nothing is removed while your app has a transaction open. The next new session outside of one makes up for it.
- A table of yours that refers to these rows needs [`@db.rel.onDelete`](https://db.atscript.dev/relations/referential-actions) with `'cascade'` or `'setNull'`. Otherwise the rows cannot be removed, and your log says so.
- With Aooth from 0.2.99 on, `asc db sync` adds an index on `expiresAt`, so that these rows are found quickly.

## Count for several servers

This bean counts in Redis. It needs `spring-boot-starter-data-redis`:

```java
@Component
class RedisCounters implements Counters {
  /** Counts, and sets the time with the first one: both at once, or a counter could stay for ever. */
  private static final RedisScript<Long> HIT = RedisScript.of("""
      local n = redis.call('INCR', KEYS[1])
      if n == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
      return n
      """, Long.class);

  private final StringRedisTemplate redis;

  RedisCounters(StringRedisTemplate redis) {
    this.redis = redis;
  }

  @Override
  public long hit(String key, Duration time) {
    return redis.execute(HIT, List.of("signin:" + key), String.valueOf(time.toMillis()));
  }

  @Override
  public long count(String key) {
    String found = redis.opsForValue().get("signin:" + key);
    return found == null ? 0 : Long.parseLong(found);
  }

  @Override
  public void keep(String key, Duration time) {
    redis.expire("signin:" + key, time);
  }

  @Override
  public void reset(String key) {
    redis.delete("signin:" + key);
  }
}
```

Without such a bean, someone who guesses codes has the tries of each server, and a passkey answer that was used at one server is good at the next.

A counter that is lost too early is worse than one that stays: give Redis enough memory, and set its `maxmemory-policy` to `noeviction` or `volatile-ttl`.

## Forged requests

There is no token against them, as the starter needs none: its cookies are `SameSite=Lax`, a request that changes something and comes from another site counts as nobody's, and its endpoints take only JSON.

::: warning
An endpoint **of the app** that takes an HTML form is open to pages on other subdomains of the same site. Take JSON there, or check the header `Origin`.
:::

## Bodies that come in late

A client can send the headers of a request and keep the body back for minutes. If the body took longer than a second, the starters look up the session, the authorities and the [roles](/access/) again when it is in, before your endpoint is called. A right that was taken away meanwhile is gone.

- This holds for JSON, forms, uploaded files and `HttpEntity`. The body of such a request is held in memory before the endpoint is called, so let your gateway or proxy limit its size.
- An endpoint that reads the body itself, from an `InputStream` or the `HttpServletRequest`, gets it as it arrives, and nobody asks again. With roles it can do so: `access.refresh()`, then `access.require(resource, action)`, before it keeps the result.
- This is for methods of controllers. An endpoint made of a `RouterFunction` asks again itself, in the same way.
- Someone signed in by other means than the auth starter is not looked up again, but what your `CurrentSubject` reads is. If your app finds out something about the user before the body is read, and keeps it for the request, declare a bean of type `LateBodyCheck`.

## Transactions

`login`, `check`, `changePassword`, `reauthenticate` and `verifyTotp` of `Users` and `check` of `RecoveryCodes` refuse to run in a transaction. If one is rolled back, the count of wrong tries would go with it.

## One table for Java and TypeScript

A Java server and one with `@aooth/auth-moost` can share the tables of users and sessions, and users stay signed in at both. The one with TypeScript needs `tokens: { hashAtRest: true }`; until all its sessions are over, use `Sessions…keys(Keys.MIGRATING)`.

[Passkeys](/users/passkeys) work at both, when both name the same `rp-id`. A Java server without `atscript.auth.passkeys.rp-id` cannot check one: an account whose only second factor is a passkey gets 403 `AOOTH_ACCOUNT_CANNOT_SIGN_IN` there. [Recovery codes](/users/recovery-codes) work at both too: switch them on at both.

One thing is stricter in Java: `login` and the other methods named above refuse to run in a transaction.

## See also

- [All settings](/reference/settings): limits, times and cookies
- [Workflow states](/workflows/states)
- [Roles](/access/)
