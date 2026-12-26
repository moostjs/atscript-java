---
outline: deep
description: "Give users of a Spring Boot app one-time codes for the day when they lose their phone or passkey: the setting, the forms, the messages and your own code."
---

# Recovery Codes

A user who loses their phone cannot show their second factor any more. With recovery codes they sign in all the same: with the password and one of ten codes they saved before. Each code works once.

```properties
atscript.auth.recovery-codes=true
```

Without it there are none, and codes that exist are not accepted.

The codes are in a column of the user table. It came with `@aooth/user` 0.2.87: raise the package if yours is older, and run `asc db sync`. Without the column the app does not start.

## The page

The form that shows new codes needs one more component. Add `AsCopy` on **every** page with one of these [forms](/users/#the-page), also that of invitations:

```ts
import { AsConsentArray, AsCopy, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders } from '@atscript/vue-aooth'

const components = { AsConsentArray, AsCopy, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders }
```

## What users see

| When | |
| --- | --- |
| They have set up a second factor, and have no codes | the ten codes, with a button to copy them. They count once the user has clicked "I have saved them" |
| They are asked for the second factor | a button "Use a recovery code". Capitals, spaces and dashes do not matter |
| They have signed in with one, and three or fewer are left | how many there are |
| `auth/add-mfa/flow` | "Make new recovery codes". Those from before stop working |

Users who had a second factor before you switched this on get no codes by themselves. Tell them that they can make some.

## Good to know

- Recovery codes are no second factor of their own. Someone who has only a password gets none, and the codes go with the last factor of an account.
- A code stands in for the second factor, never for the password.
- Wrong codes count together with wrong passwords, and [lock the account](/users/sign-in#passwords).
- The browser does not become a trusted one.
- The table has only hashes. Nobody can read the codes again, not even an administrator.

## Tell the user

[`deliver`](/users/sign-in#messages) gets two more kinds of messages. Send both: it may not have been the user.

```java
case RECOVERY_CODE_USED -> "Somebody has signed in to your account with a recovery code. " + message.left() + " are left.";
case RECOVERY_CODES_MADE -> "New recovery codes were made for your account. The old ones no longer work.";
```

`RECOVERY_CODE` is something else: a code for a user who has forgotten their password.

To send someone who used a code to the page where they set up a new second factor:

```java
@Override
protected String goesTo(SignInState state) {
  return state.recoveryCodesLeft() == null ? "/" : "/security";
}
```

`recoveryCodesLeft()` is null for everyone who signed in without a code.

## In your own code

The bean `RecoveryCodes<AppUser>` is for pages of your own:

| | |
| --- | --- |
| `left(userId)` | how many codes a user has left |
| `create(userId)` | makes ten new codes and returns them, to be shown once. Only for a user who has just shown their second factor |
| `check(userId, code)` | uses a code up, and returns how many are left. A wrong one throws a `UserException` of type `MFA_INVALID`. Not in a transaction |

If a user has lost both the second factor and the codes, an administrator who knows them can take the factor away: `users.removeFactor(userId, "totp")`.

## See also

- [Signing in](/users/sign-in)
- [Passkeys](/users/passkeys)
- [Before going live](/users/production)
