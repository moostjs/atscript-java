---
outline: deep
---

# Signing In

What happens between the password and the session is decided by methods of the app's `AtSignIn` bean. Each gets the `SignInState`: `state.userId()`, `state.firstLogin()`, and `state.app()`, a map for what the app wants to remember until the user is signed in. The [overview](/users/) has the setup.

## Second factors

```java
@Override
protected Factors factors(SignInState state) {
  return isAdmin(state.userId()) ? Factors.required("totp") : Factors.offered("totp", "email", "sms");
}
```

| | A user with a factor | A user without one |
| --- | --- | --- |
| `Factors.none()` | is not asked | is not asked |
| `Factors.offered(…)` | shows it | is asked to set one up, and may skip that |
| `Factors.required(…)` | shows it | has to set one up |

`totp` is an authenticator app. `email` and `sms` are codes that go to `deliver`. `passkey` is a fingerprint, a face or a security key: it needs a [setting](/users/passkeys).

| Method | |
| --- | --- |
| `trust` | `TrustDevices.ASK` or `ALWAYS`: no second factor in the same browser for `atscript.auth.devices.trusted-for` (a day). It needs the `deviceSecret` of the `Users`; without it no browser is trusted, and the log says so |
| `stepUp` | a reason to show a factor again, as for a sign-in from an unusual place. A trusted browser is not enough then, and a user without a factor has to set one up. With `Factors.none()` it has no effect, and the log warns of that |
| `fixedFactors` | factors the user can neither remove nor replace |
| `addressOf` | the address of a factor where the user has no choice, as that of their company |
| `needsEmail`, `needsPhone` | the user has to give an address when they sign in, and show that it is theirs |

For example, a code by email for administrators only, and a box "Trust this device" for the others who have a factor:

```java
@Override
protected Factors factors(SignInState state) {
  return isAdmin(state.userId()) ? Factors.required("email") : Factors.offered("totp");
}

@Override
protected TrustDevices trust(SignInState state) {
  return isAdmin(state.userId()) ? TrustDevices.NO : TrustDevices.ASK;
}
```

A user who is signed in adds, replaces and removes factors with `auth/add-mfa/flow`. They show one they have first, or without one type their password again. Who has neither gets a code at their verified address.

### Open it at one item {#operation}

Your profile page may list the factors itself. Then say in the start what the user has picked, and the flow leaves out its menu:

```vue
<AsWfForm
  name="auth/add-mfa/flow"
  path="/auth/add-mfa"
  :input="{ operation: `remove:passkey:${passkey.id}` }"
/>
```

| `operation` | The user goes to |
| --- | --- |
| `add:<kind>` | the setup of an `email`, `sms`, `totp` or `passkey` |
| `replace:<kind>` | the setup of a new one in its place. Not for a passkey |
| `remove:<kind>` | the question whether to remove it |
| `remove:passkey:<id>` | the same for one [passkey](/users/passkeys), with its `id` from `passkeys.of(userId)` |
| `recovery-codes` | a new list of [recovery codes](/users/recovery-codes), if you turned them on |

The proof still comes first, and nothing is removed without a click of the user. If the operation is not possible, the menu opens as usual, for example when the passkey is already gone. To forbid something, override `factors` or `fixedFactors`. A menu form of your own that offers less is not enough, because this start skips it.

## Passwords

| Where | |
| --- | --- |
| `Users…rules(…)` | what a new password must be like. `PasswordRule.minLength(12)` and others are checked in the form as well |
| `Users…history(5)` | the last five cannot be used again |
| `Users…maxAge(…)` | a password has to be changed after this time |
| `Users…lockout(…)` | when wrong passwords lock an account; after 10 for 15 minutes by default |
| `mustChangePassword` | whether this user needs a new password now |
| `atscript.auth.lockouts` | what is said of a locked account. `alike` (the default) counts the tries with every name, whether there is an account or not, so the message tells nobody which exist. Only a user locked by the app itself, as with `users.lock`, reads that at the first try with the right password |

A user with a second factor shows it before they choose a new password. Changing a password ends the other sessions of the user, unless `endsOtherSessions` says no.

A sign-in that is left open ends a day after the password, code or link was accepted, whatever `atscript.workflow.expires-after` says. It ends at once with 410 `SIGN_IN_AGAIN` when the second factor or the passkey it has shown is taken off the account.

## What users agree to

`consents` returns what a user has not agreed to yet, and `save` keeps the answers. They are asked in the form for a new password, if there is one, and else in one of their own.

```java
@Override
protected List<Consent> consents(SignInState state) {
  return terms.acceptedBy(state.userId())
      ? List.of()
      : List.of(new Consent("terms", "I accept the [terms](/terms)", "Please accept the terms", "2"));
}

@Override
protected void save(SignInState state, List<Consent.Answer> answers) {
  answers.forEach(one -> terms.keep(state.userId(), one.id(), one.version(), one.accepted()));
}
```

`terms` is a bean of the app. Override both methods: without `save`, signing in fails as soon as a user has answered. The third value of a `Consent` is the message for a user who does not agree. Null makes it optional.

## Where to go, and who else is told

| Method | |
| --- | --- |
| `goesTo` | the page after signing in; null leaves that to the page with the form |
| `sessionLimit` | in how many places a user may be signed in, and what happens then. `refuses` counts the places with an access token that is good now, so a forgotten browser keeps nobody out |
| `tellsNewDevice` | a message of kind `NEW_DEVICE` for a sign-in from a browser not seen before |
| `session` | fields of the app in the session, or another lifetime for it |
| `afterLogin`, `afterPasswordChanged`, `afterFactorsChanged` | called when it has happened. An exception from `afterLogin` keeps the user out |

```java
/** Three places at most: at the fourth, the user is asked to end the others. */
@Override
protected SessionLimit sessionLimit(SignInState state) {
  return new SessionLimit(3, false);
}

/** Admins have to sign in again after a working day. */
@Override
protected Sessions.Grant session(SignInState state) {
  Sessions.Grant session = new Sessions.Grant();
  return isAdmin(state.userId()) ? session.refreshTime(Duration.ofHours(10)) : session;
}

/** Where the browser goes next. */
@Override
protected String goesTo(SignInState state) {
  return state.firstLogin() ? "/welcome" : "/";
}
```

## Your own fields and forms

A form of the app extends the one it replaces. The forms are in `@aooth/auth-moost`, and use the annotations of two more plugins. Add the three packages to the `devDependencies` of `package.json`:

```json
"@aooth/auth-moost": "^0.2.89",
"@atscript/moost-wf": "^0.1.257",
"@atscript/ui-fns": "^0.1.257"
```

```js
// atscript.config.mjs
import wf from '@atscript/moost-wf/plugin'
import uiFns from '@atscript/ui-fns/plugin'

plugins: [dbPlugin(), ui(), uiFns(), wf(), aooth()],
```

Then the form:

```atscript
import { LoginCredentialsForm } from '@aooth/auth-moost/atscript/models.as'

export interface CompanyLogin extends LoginCredentialsForm {
    @meta.label 'Company'
    company?: string
}
```

```java
@Override
protected Map<SignInForm, Class<?>> forms() {
  return Map.of(SignInForm.LOGIN, CompanyLogin.class);
}

@Override
protected void received(SignInState state, SignInForm form, Map<String, Object> values) {
  if (form == SignInForm.LOGIN) {
    state.app().put("company", values.get("company"));
  }
}
```

The forms with nothing but a button (`LINK_OPENED`, `SESSION_LIMIT`, `SEND_CODE`, `REMOVE_FACTOR`, `NEW_RECOVERY_CODES`, `FEW_RECOVERY_CODES`) have a hidden field `confirmed` that says the user has clicked. A form of the app in their place keeps it by extending them; without it the app does not start. A client that is written by hand sends `{"formData": {"confirmed": "yes"}}`.

`firstLogin` is for more forms before a user signs in for the first time. It is a step as in any [workflow](/workflows/forms): return `step.ask(Welcome.class)` until the user has sent it, and then null.

::: warning
`values` has passwords and codes too. Keep only fields of your own in `state.app()`: it is stored.
:::

## Messages

```java
@Override
protected void deliver(SignInMessage message) {
  String text = switch (message.kind()) {
    case CODE, ADDRESS_CODE, RECOVERY_CODE, SIGN_UP_CODE -> "Your code is " + message.code();
    case LOGIN_LINK -> "Sign in here: " + message.link();
    case RECOVERY_LINK -> "Choose a new password here: " + message.link();
    case INVITATION -> "You are invited: " + message.link();
    case NEW_DEVICE -> "Somebody has signed in to your account from a new device.";
    case PASSKEY_ADDED -> "The passkey \"" + message.device() + "\" was added to your account.";
    case RECOVERY_CODE_USED -> "Somebody has signed in with a recovery code. " + message.left() + " are left.";
    case RECOVERY_CODES_MADE -> "New recovery codes were made for your account.";
  };
  if (message.method().equals("sms")) {
    texts.send(message.recipient(), text);
  } else {
    mail.send(message.recipient(), text);
  }
}
```

`mail` and `texts` are beans of the app. The `switch` has no `default` on purpose: if a version adds a kind, the compiler tells you.

`deliver` gets a `SignInMessage`: its `kind`, the `method` (`email` or `sms`), the `recipient`, a `code` or a `link`, how long that is good, and the `language` of the request. One about a sign-in from a new device has the `device`, such as `Firefox on Windows`; one about a new passkey has its name there. The app writes the text. If it throws, the error goes to the log, and the user reads that nothing was sent and can ask again. Texts of forms and errors are translated by a [`Translator`](/models/#messages-in-other-languages), with the codes of aooth.

## See also

- [Passkeys](/users/passkeys)
- [Recovery codes](/users/recovery-codes), for a lost second factor
- [Recovery, sign-up and invitations](/users/accounts)
- [Before going live](/users/production)
- [All settings](/reference/settings#signing-in)
