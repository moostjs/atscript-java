# sign-in (what `AtSignIn` can decide)

The app's one `AtSignIn` bean ([users.md](users.md)) decides by overriding methods. Each gets the `SignInState`: `userId()`, `email()`, `username()`, `roles()`, `firstLogin()`, and `app()`, a map for what the app wants to remember.

```java
@Component
class SignIn extends AtSignIn<AppUser> {
  @Override
  protected void deliver(SignInMessage message) {
    String text = switch (message.kind()) {      // no default: a new kind is then an error of the compiler
      case CODE, ADDRESS_CODE, RECOVERY_CODE, SIGN_UP_CODE -> "Your code is " + message.code();
      case LOGIN_LINK -> "Sign in here: " + message.link();
      case RECOVERY_LINK -> "Choose a new password here: " + message.link();
      case INVITATION -> "You are invited: " + message.link();
      case NEW_DEVICE -> "New sign-in from " + message.device();
      case PASSKEY_ADDED -> "The passkey \"" + message.device() + "\" was added";   // its name: free text of a user
      case RECOVERY_CODE_USED -> "Someone signed in with a recovery code, " + message.left() + " are left";
      case RECOVERY_CODES_MADE -> "New recovery codes were made";
    };
    mail.send(message.recipient(), text);        // message.method() is "email" or "sms"
  }

  @Override
  protected Factors factors(SignInState state) {
    return isAdmin(state.userId()) ? Factors.required("totp") : Factors.offered("totp", "email");
  }
}
```

A profile page that lists the factors itself starts `auth/add-mfa/flow` at one item, without the menu: `:input="{ operation: 'add:totp' }"` on `AsWfForm`. Also `replace:<kind>`, `remove:<kind>`, `remove:passkey:<id>` and `recovery-codes`. The proof and the click for a removal stay; what is not possible opens the menu. Forbid with `factors` / `fixedFactors`, not with a menu form of your own.

## What to override

| For | Methods (default) |
| --- | --- |
| second factors | `factors` (all offered), `trust` (`TrustDevices.NO`), `stepUp`, `fixedFactors`, `addressOf`, `needsEmail`, `needsPhone` |
| passwords | `mustChangePassword`, `endsOtherSessions` (yes); rules, `history`, `maxAge` and `lockout` are on the builder of `Users` |
| passkeys | `offersPasskey` (no): ask for one after a sign-in with a password |
| terms | `consents` with `save` |
| the session | `goesTo`, `sessionLimit` (none), `session`, `tellsNewDevice` (no) |
| own fields and forms | `forms`, `received`, `firstLogin` |
| a forgotten password | `recovery` (`RecoveryWay.CODE`), `recoversByFactor`, `recoveryUnlocks`, `signsInAfterRecovery` (all no) |
| links in the sign-in form | `alternatives`: `new Alternatives("/recover", "/signup", true)`; the third offers a link instead of a password; `false` as a fourth takes the passkey button away |
| sign-up | `takesSignUps` (no), `signsUpWithUsername` (no), `newUser` |
| invitations | `mayInvite` (no), `rolesToGive` (none), `invitesAgain` (yes), `returnsInvitations` (no), `choosesUsername` (no), `signsInAfterInvitation` (yes), `newUser` |
| afterwards | `afterLogin`, `afterPasswordChanged`, `afterFactorsChanged`, `afterRecovery`, `afterSignUp`, `afterInvitation` |

`Factors.none()` asks nobody, also who has a factor. `offered` asks who has one, and lets the others skip setting one up. `required` makes everyone set one up.

## Links

```yaml
atscript.auth.links:
  login: https://shop.example/login             # full addresses of pages with <AsWfForm token-transport="query">
  recovery: https://shop.example/recover
  invitation: https://shop.example/invitation
```

Also `time` (15m), `invitation-time` (7d), `sent` (10 an hour), `same-browser` (false). Others under `atscript.auth`: `lockouts` (`alike`, `hidden`, `told`), `codes.*`, `devices.trusted-for` (1d), `issuer`, `login-url`. All: https://java.atscript.dev/reference/settings

## Passkeys

```yaml
atscript.auth.passkeys:
  rp-id: shop.example                 # no passkeys without it. Never change it: all would stop working
  origins: https://shop.example       # exact, with the port; in development localhost and http://localhost:5173
```

Then the form to sign in has a button for them, the second factors include `passkey`, and `auth/add-mfa/flow` adds and removes them. Every page with these forms needs `AsPasskey` from `@atscript/vue-aooth` / `react-aooth` among its components. For your own pages inject `Passkeys<AppUser>`: `of(id)`, `rename`, `remove`. A refused one has its `reason` in the log only. Details: https://java.atscript.dev/users/passkeys

## Recovery codes

`atscript.auth.recovery-codes: true` gives users ten one-time codes when they set up a second factor, for the day when it is lost. Off by default. Needs the column `recoveryCodes` (`@aooth/user` ^0.2.87, then `asc db sync`; without it the app does not start), and `AsCopy` among the components of every page with these forms. Bean `RecoveryCodes<AppUser>`: `left(id)`, `create(id)`, `check(id, code)`. `state.recoveryCodesLeft()` is not null after a sign-in with one. `Kind.RECOVERY_CODE` is not about these: it is a code for a forgotten password. Details: https://java.atscript.dev/users/recovery-codes

## Rules

| # | Rule |
| --- | --- |
| 1 | **`rolesToGive` returns only roles this user may give.** Otherwise an editor invites an admin. With it, name the roles of `newUser` there too, or only some users can send an invitation again. |
| 2 | Sign-up and inviting are off until `takesSignUps` and `mayInvite` say yes. Showing the button in `alternatives` does not switch sign-up on. |
| 3 | `consents` without `save` compiles, and fails when a user answers. |
| 4 | `trust` needs the `deviceSecret` of `Users`. Without it no browser is trusted, and only the log says so. |
| 5 | `stepUp` has no effect with `Factors.none()`. |
| 6 | A link needs its page in `atscript.auth.links`; without it asking for one fails. |
| 7 | For recovery and links `deliver` runs in another thread, without the request: no `SecurityContextHolder`, no request scope, and errors go to the log only. With a queue of your own override `later`. |
| 8 | `values` in `received` has passwords and codes: put only fields of your own into `state.app()`, which is stored. |
| 9 | An own form `extends` the one it replaces (from `@aooth/auth-moost/atscript/models.as`), and is named in `forms()`: `Map.of(SignInForm.LOGIN, CompanyLogin.class)`. It keeps all fields of that one; without the hidden `confirmed` of a form with only a button the app does not start. The build needs `@aooth/auth-moost`, `@atscript/ui-fns` and `@atscript/moost-wf`, and the plugins `uiFns()` and `wf()` beside `aooth()`. |
| 10 | A form with only a button needs the click: a client of your own sends `{"formData": {"confirmed": "yes"}}`. Opening a link does not use it up. |
| 11 | Do not tell whether an account exists: `atscript.auth.lockouts: told` does, the default `alike` does not. |
| 12 | A link to sign in replaces the password only: a second factor is still asked for. |
| 13 | An exception from `afterLogin` keeps the user out. |
| 14 | With an own `factors`, name `passkey` there as long as users have passkeys: a passkey counts as a second factor, and is asked for. |
| 15 | In an app with tenants override `invitesAgain`, or one tenant can take over an invitation of another. |

See also: https://java.atscript.dev/users/sign-in, https://java.atscript.dev/users/accounts
