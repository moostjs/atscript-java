# users (sign-in: setup, managing users, going live)

`atscript-auth-spring-boot-starter`: passwords, second factors, passkeys, recovery, sign-up, invitations. The forms are those of the components in `@atscript/vue-aooth` / `react-aooth`. What the flows ask for: [sign-in.md](sign-in.md). If a TypeScript app has the users already, sign in there by OpenID Connect (https://java.atscript.dev/access/sign-in).

## Models

`devDependencies`: `@aooth/user`, `@aooth/auth`, `@aooth/arbac-moost`, all `^0.2.89`. In the config `import aooth from '@aooth/arbac-moost/plugin'` with `aooth()` in the plugins.

```atscript
import { AoothUserCredentials } from '@aooth/user/atscript-db/model.as'
import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model.as'
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@db.table 'users'
export interface AppUser extends AoothUserCredentials {
    @db.index.unique 'email_idx'
    @db.column.collate 'nocase'
    @aooth.user.email
    email?: string

    @arbac.role
    roles?: string[]
}

@db.table 'sessions'
export interface AppSession extends AoothAuthCredential {
    @aooth.auth.metadata
    @db.json
    metadata?: AoothCredentialMetadataBase
}

@db.table 'workflow_states'
export interface WorkflowState extends AsWfStateRecord {
    @meta.id
    @db.default.uuid
    id: string
}
```

## Beans

```java
@Configuration
class Accounts {
  @Bean
  Users<AppUser> users(Database database, @Value("${app.device-secret}") String secret) {
    return Users.of(AppUser.TYPE, database).rules(PasswordRule.minLength(12)).deviceSecret(secret).build();
  }

  @Bean TableSessions tableSessions(Database database) { return new TableSessions(AppSession.TYPE, database); }

  @Bean TableStates tableStates(Database database) { return new TableStates(WorkflowState.TYPE, database); }

  @Bean
  Sessions sessions(TableSessions table) {
    return Sessions.in(table)
        .accessTime(Duration.ofMinutes(15))
        .refresh(Refresh.sliding(Duration.ofDays(14)))
        .build();
  }

  @Bean
  HeldStates states(TableStates table) { return new HeldStates(table, Duration.ofHours(1)); }
}

@RestController
@RequestMapping("/auth")
class AuthController extends AtAuthController {}

@Component
class SignIn extends AtSignIn<AppUser> {
  @Override
  protected void deliver(SignInMessage message) { /* see sign-in.md */ }
}
```

```yaml
spring.application.name: Shop                  # the name in authenticator apps
atscript.workflow.secret: ${WORKFLOW_SECRET}   # openssl rand -hex 32
app.device-secret: ${DEVICE_SECRET}            # another one
```

Own paths (without this bean every request but signing in needs a user, also the web page):

```java
@Bean
SecurityFilterChain security(HttpSecurity http) throws Exception {
  return http.with(new AtscriptSignIn(), signIn -> {})
      .authorizeHttpRequests(all ->
          // "/" is forwarded to index.html: without FORWARD it is a 401
          all.dispatcherTypeMatchers(DispatcherType.FORWARD, DispatcherType.ERROR).permitAll()
              .requestMatchers("/auth/**", "/", "/login", "/assets/**").permitAll()
              .anyRequest().authenticated())
      .build();
}
```

Open each page for someone not signed in (sign-in form, pages of links), and send routes of the page to `index.html` with a `@Controller` that returns `"forward:/index.html"`.

With roles: `CurrentSubject.in(new UserTable<>(AppUser.TYPE, database))`. In a controller: `@AuthenticationPrincipal Session session`.

In the browser: `<AsWfForm path="/auth/trigger" name="auth/login/flow" token-transport="query">` with `installDynamicResolver()` from `@atscript/ui-fns`, and the components of `@atscript/vue-aooth`. Other workflows there: `auth/recovery/flow`, `auth/signup/flow`, `auth/invite/start`; at `/auth/change-password`: `auth/change-password/flow`; at `/auth/add-mfa`: `auth/add-mfa/flow`. Also `GET /auth/status`, `POST /auth/refresh`, `POST /auth/logout`, `GET /auth/sessions`.

Nothing renews the access token by itself: when it is over, tables answer 401. `const authed = createAuthedFetch({ refreshPath: '/auth/refresh', onLogout })` from `@aooth/auth/client`, then `setDefaultClientFactory((url, options) => new Client(url, { ...options, fetch: authed }))` (`@atscript/ui`, `@atscript/db-client`), and `:fetch="authed"` on an `<AsWfForm>` for signed-in users, never on the sign-in form.

## In your code

```java
users.checkRules(password);
User<AppUser> user = users.create("ann", password, Map.of("email", "ann@example.com", "roles", List.of("member")));
users.activate(user.id());

users.update(id, Map.of("roles", roles));
users.setPassword(id, password);   sessions.revokeAll(id);
users.deactivate(id);              sessions.revokeAll(id);
users.lock(id, "Complaints", Duration.ofDays(1));   users.unlock(id);
users.remove(id);                  sessions.revokeAll(id);
users.findByHandle("ann@example.com");

// a token for a script; shown this once
sessions.start(me.userId(), new Sessions.Grant()
    .kind("script").about("label", label).accessTime(Duration.ofDays(90)).noRefresh()).access();
sessions.of(me.userId(), "script");   // lastSeenAt is 0 unless the bean Sessions has .seen(Sessions.Seen.REQUEST):
                                      // about one write per token in five minutes; .seen(Duration) for another time.
                                      // Seen.REFRESH is free, but tokens without a refresh token never get a time
```

## Rules

| # | Rule |
| --- | --- |
| 1 | **Being signed in is the only thing asked of a request**: any user reads and writes all tables until there are [roles](roles.md). |
| 2 | `AoothUserCredentials` has no field for roles: add `roles`, as above. Invitations write to a field of that name. |
| 3 | The name Spring Security has for a user is their id. Do not put `@arbac.userId` on the email of this table. |
| 4 | A field with `@aooth.user.email` or `@aooth.user.phone` needs `@db.index.unique`, or the app does not start. |
| 5 | PostgreSQL and SQLite tell `Ann@` from `ann@`: `@db.column.collate 'nocase'` on the email, and on `username`. |
| 6 | Exactly one bean that keeps states for tokens used once (`HeldStates`), whatever its name. Use it for your own workflows too: `run.keepIn("states")`. A second one stops the app. |
| 7 | A `SecurityFilterChain` of the app without `http.with(new AtscriptSignIn(), …)` does not know the sessions: everyone is a stranger. |
| 8 | `create` makes a user who is not active and asks no password rules: call `checkRules` before and `activate` after. A password of null lets nobody in until they choose one. |
| 9 | `deactivate`, `lock` and `setPassword` leave access tokens good: `revokeAll` too, last, and after the COMMIT of a transaction. A lock set with `lock` is told to the right password only; a wrong one is `INVALID_CREDENTIALS`. |
| 10 | `UserException` is not made into an answer in endpoints of your own: catch it and `throw e.answer()`, or the client gets a 500. Not at a sign-in of your own: there answer the same for each reason. |
| 11 | `login`, `check`, `changePassword`, `reauthenticate`, `verifyTotp` refuse to run in a transaction. |
| 12 | Never write `password`, `account`, `mfa` or `passkeys` with `Rows`: use `Users`. A table controller for this model shows them to whoever may read it: hide `password`, `account`, `mfa`, `passkeys`, `recoveryCodes`, `trustedDevices`, `seenDevices`, and make their fields not writable. |
| 13 | A token for a script may do all its user may. Where only people should get in: `me.kind().equals(Sessions.SESSION)`. |
| 14 | `atscript.auth.tokens-in-body: true` is for programs. In a browser leave the tokens in the cookies. |
| 15 | An endpoint of your own that takes an HTML form is open to pages on other subdomains: take JSON, or check `Origin`. |

## Before going live

1. HTTPS: the cookies go over nothing else, except to `localhost`. For Safari set `atscript.auth.cookie.secure: false` while you develop, never later.
2. Behind a proxy: `server.forward-headers-strategy: native`, and the proxy replaces `X-Forwarded-For`. Else all users share one address and its limits.
3. A limit of requests per client at the gateway for `/auth/trigger`, and one for the size of bodies.
4. More than one server: a bean of type `Counters` that counts for all. Else each server gives whoever guesses its own tries, and a used passkey answer is good at the next server. One with Redis: https://java.atscript.dev/users/production#count-for-several-servers
5. A nightly job: `tableStates.removeOver(Duration.ofDays(1))`. Sessions need none: `TableSessions` removes rows 24 hours after they are over, a few with every hundredth new one, never in a transaction of the app. Longer: `.keepOver(Duration)`; never: `.keepOverForGood()` with a job that calls `removeOver()`. A table that refers to them needs `@db.rel.onDelete`.
6. An endpoint that reads a long body itself, from an `InputStream`: with roles call `access.refresh()` and `access.require(…)` again before keeping the result.

See also: https://java.atscript.dev/reference/settings (all `atscript.auth.*`), https://java.atscript.dev/users/ , https://java.atscript.dev/users/manage
