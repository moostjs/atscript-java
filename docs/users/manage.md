---
outline: deep
description: "Create, block and remove users, change roles and passwords, and give out tokens for scripts from the code of a Spring Boot app."
---

# Manage Users in Your Code

The beans [`Users` and `Sessions`](/users/#the-beans) are also for your own code: a page for administrators, an import, a job. Both are in `dev.atscript.auth`.

## Create, block, remove

```java
@Service
class MemberService {
  private final Users<AppUser> users;
  private final Sessions sessions;

  MemberService(Users<AppUser> users, Sessions sessions) {
    this.users = users;
    this.sessions = sessions;
  }

  String add(String name, String email, String password) {
    users.checkRules(password);
    User<AppUser> user = users.create(name, password, Map.of("email", email, "roles", List.of("member")));
    users.activate(user.id());
    return user.id();
  }

  /** Cannot sign in any more, and is signed out everywhere. */
  void block(String id) {
    users.deactivate(id);
    sessions.revokeAll(id);
  }

  void unblock(String id) {
    users.activate(id);
  }

  /** Cannot sign in for a day; who is signed in stays so. */
  void pause(String id) {
    users.lock(id, "Too many complaints", Duration.ofDays(1));
  }

  // …
}
```

- `create` does not ask the password rules; `checkRules` does, and throws a `UserException` with what is missing. In an endpoint of your own catch it and `throw e.answer()`: the client gets the reasons at the field `newPassword`, in its language. A password of `null` lets nobody in until the user [chooses one](/users/accounts#a-forgotten-password).
- `deactivate` keeps a user from signing in and from renewing a session. `revokeAll` ends the sessions there are at once. Call it last, and after the COMMIT if you change the user in a transaction: somebody who signs in at that moment gets no session then.
- `lock` without a time holds until `unlock`. Only someone who enters the right password is told of it.
- `users.findByHandle("ann@example.com")` finds a user by any name they can sign in with.

## Change roles and passwords

```java
void changeRoles(String id, List<String> roles) {
  users.update(id, Map.of("roles", roles));
}

void resetPassword(String id, String password) {
  users.setPassword(id, password);
  sessions.revokeAll(id);
}

void remove(String id) {
  users.remove(id);
  sessions.revokeAll(id);
}
```

`update` is for the fields of your model. With [roles from the same table](/access/#who-is-signed-in), a change counts at the next request.

::: warning
Who may call these methods is up to you: protect the endpoints with [roles](/access/endpoints) or Spring Security.
:::

To list the passkeys of a user, or take one away that is on a lost device, see [passkeys in your own code](/users/passkeys#in-your-own-code).

## Tokens for scripts

A user can make a token for a script, see their tokens and end one:

```java
@RestController
@RequestMapping("/api/tokens")
class TokenController {
  private final Sessions sessions;

  TokenController(Sessions sessions) {
    this.sessions = sessions;
  }

  /** The token is shown this once: the table has only a hash of it. */
  @PostMapping
  Map<String, String> create(@AuthenticationPrincipal Session me, @RequestParam("label") String label) {
    if (!me.kind().equals(Sessions.SESSION)) {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN, "A script makes no tokens");
    }
    String token = sessions.start(me.userId(), new Sessions.Grant()
        .kind("script")
        .about("label", label)
        .accessTime(Duration.ofDays(90))
        .noRefresh()).access();
    return Map.of("token", token);
  }

  @GetMapping
  List<SessionInfo> list(@AuthenticationPrincipal Session me) {
    return sessions.of(me.userId(), "script");
  }

  @DeleteMapping("/{id}")
  void end(@AuthenticationPrincipal Session me, @PathVariable("id") String id) {
    sessions.endSession(me.userId(), id);
  }
}
```

The script sends it as a bearer token:

```bash
curl -H "Authorization: Bearer $TOKEN" https://shop.example/api/orders/query
```

- `kind` is a name of your own. It tells such tokens from people who sign in, whose kind is `Sessions.SESSION`.
- A script may do all that its user may. Look at `me.kind()` where only people should get, as in `create` above: otherwise a stolen token could make itself another one.
- The list has `sessionId`, `createdAt`, `expiresAt` and the label in `metadata`, never the token.

### When a token was used last {#last-seen}

To let people see which token they no longer need, say so where you make the [bean `Sessions`](/users/):

```java
.seen(Sessions.Seen.REQUEST)
```

Each session in a list then has `lastSeenAt`, the time of the last request or refresh in milliseconds, up to five minutes old. It costs about one small write in five minutes for each token in use.

| `seen(…)` | `lastSeenAt` is |
| --- | --- |
| `Seen.NEVER` (default) | 0: not noted |
| `Seen.REFRESH` | the last refresh. It costs nothing, but a token without a refresh token never has it |
| `Seen.REQUEST` | the last request or refresh |
| `Duration.ofHours(1)` | the same, up to an hour old. `Duration.ZERO` writes with each request |

If the time cannot be written, for example in a read-only database, the request goes on, and the first failure is in the log.

For a token of a script, 0 means: not used since you turned this on. For people who sign in, the time of a request goes when their access token is over. Show `createdAt` where it is 0, not "never used".

## See also

- [Users and sign-in](/users/)
- [Roles](/access/)
- [Before going live](/users/production)
