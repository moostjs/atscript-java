---
outline: deep
---

# Users and Sign-In

Let users sign in to a Spring Boot app with a password and a second factor, reset a forgotten password, sign up, and be invited. Add the starter `dev.atscript:atscript-auth-spring-boot-starter`. It has the workflows and forms of `@aooth/auth-moost`, so the Vue components of [`@atscript/vue-aooth`](https://ui.atscript.dev) work with a Java server as they are.

If a TypeScript app of yours has the users already, let them [sign in there](/access/sign-in) instead.

## The tables

Users, their sessions and the forms they are in the middle of are three tables. Their models extend those of the npm packages, which are needed only when classes are generated:

```bash
npm install --save-dev @aooth/user @aooth/auth @aooth/arbac-moost
```

The last one has the plugin that knows the annotations `@aooth.*`:

```js
// atscript.config.mjs
import aooth from '@aooth/arbac-moost/plugin'

plugins: [dbPlugin(), ui(), aooth()],
```

```atscript
import { AoothUserCredentials } from '@aooth/user/atscript-db/model.as'
import { AoothAuthCredential, AoothCredentialMetadataBase } from '@aooth/auth/atscript-db/model.as'
import { AsWfStateRecord } from '@atscript/java/workflow-states'

@db.table 'users'
export interface AppUser extends AoothUserCredentials {
    @db.index.unique 'email_idx'
    @aooth.user.email
    email?: string

    // for the roles of the app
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

Generate the classes and run `asc db sync`, as in the [setup](/guide/setup).

## The beans

```java
@Configuration
class Accounts {
  @Bean
  Users<AppUser> users(Database database, @Value("${app.device-secret}") String secret) {
    return Users.of(AppUser.TYPE, database)
        .rules(PasswordRule.minLength(12))
        .deviceSecret(secret)
        .build();
  }

  @Bean
  Sessions sessions(Database database) {
    return Sessions.in(new TableSessions(AppSession.TYPE, database))
        .accessTime(Duration.ofMinutes(15))
        .refresh(Refresh.sliding(Duration.ofDays(14)))
        .build();
  }

  @Bean
  HeldStates states(Database database) {
    return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofHours(1));
  }
}
```

```java
@RestController
@RequestMapping("/auth")
class AuthController extends AtAuthController {}
```

```java
@Component
class SignIn extends AtSignIn<AppUser> {
  @Override
  protected void deliver(SignInMessage message) {
    mail.send(message.recipient(), "Your code: " + message.code());
  }

  @Override
  protected Factors factors(SignInState state) {
    return Factors.offered("totp", "email");
  }
}
```

```yaml
spring.application.name: Shop          # the name in authenticator apps
atscript.workflow.secret: ${WORKFLOW_SECRET}
app.device-secret: ${DEVICE_SECRET}
```

Each secret is what `openssl rand -hex 32` gives. The app does not start without the first one, or without the bean of type `HeldStates`.

What the sign-in asks for is decided by methods of `AtSignIn`. [Signing in](/users/sign-in) has those for passwords and second factors; [recovery, sign-up and invitations](/users/accounts) has the rest.

## The page

The forms are shown by `<AsWfForm>` of `@atscript/vue-wf`. For fields as the list of consents there are components in `@atscript/vue-aooth`:

```bash
npm install @atscript/vue-wf @atscript/vue-form @atscript/vue-aooth @atscript/ui-fns qrcode
```

```ts
// main.ts: the forms of aooth have functions in them, as for the list of second factors
import { installDynamicResolver } from '@atscript/ui-fns'

installDynamicResolver()
```

```vue
<script setup lang="ts">
import { AsConsentArray, AsPasswordRules, AsQrCode, AsSsoProviders } from '@atscript/vue-aooth'
import { createDefaultTypes } from '@atscript/vue-form'
import { AsWfForm } from '@atscript/vue-wf'

const types = createDefaultTypes()
const components = { AsConsentArray, AsPasswordRules, AsQrCode, AsSsoProviders }
</script>

<template>
  <AsWfForm
    path="/auth/trigger"
    name="auth/login/flow"
    token-transport="query"
    :types="types"
    :components="components"
    @finished="() => $router.push('/')"
  />
</template>
```

With `token-transport="query"` the same page also opens the links that are sent to users.

## The first user

```java
User<AppUser> ann = users.create("ann", "a long password", Map.of("email", "ann@example.com"));
users.activate(ann.id());
```

A user signs in with their name, or with a field that has `@aooth.user.email` or `@aooth.user.phone`. A user who is not active cannot sign in.

::: tip Capitals in addresses
Whether `Ann@example.com` is found as `ann@example.com` is up to the database. PostgreSQL and SQLite tell them apart: put `@db.column.collate 'nocase'` on `username` and `email`, or two people can have what looks like one address.
:::

## The endpoints

| Endpoint | |
| --- | --- |
| `POST trigger` | the workflows for who is not signed in: `auth/login/flow`, `auth/recovery/flow`, `auth/signup/flow`, `auth/invite/start` |
| `POST change-password` | `auth/change-password/flow` |
| `POST add-mfa` | `auth/add-mfa/flow`: add, replace and remove second factors |
| `GET status` | who is signed in, or 401 |
| `POST refresh` | new tokens |
| `POST logout` | ends the session. A program whose access token is over sends `{"refreshToken": "…"}` |
| `GET sessions`, `DELETE sessions/{id}`, `DELETE sessions?others=true` | where the user is signed in |
| `GET invite/post-redemption?uid=` | what to tell someone whose invitation was used |

Browsers have their tokens in cookies that scripts cannot read. Programs send `Authorization: Bearer <token>`; with `atscript.auth.tokens-in-body: true` signing in answers with the tokens as well.

## Which requests need a user

Without a `SecurityFilterChain` of the app, all requests do, but those for signing in. With one of its own the app decides:

```java
@Bean
SecurityFilterChain security(HttpSecurity http) throws Exception {
  return http.with(new AtscriptSignIn(), signIn -> {})
      .authorizeHttpRequests(all ->
          all.requestMatchers("/auth/**", "/", "/assets/**").permitAll()
              .anyRequest().authenticated())
      .build();
}
```

In a controller of the app, `@AuthenticationPrincipal Session session` is who is signed in. For what each user may do, add [roles](/access/): `CurrentSubject.in(new UserTable<>(AppUser.TYPE, database))` reads them from the field with `@arbac.role` of the same table.

## Next

- [Manage users in your code](/users/manage): create, block, tokens for scripts
- [Signing in](/users/sign-in): passwords, second factors, devices, forms
- [Recovery, sign-up and invitations](/users/accounts)
- [Before going live](/users/production)
