---
outline: deep
description: "Let users of a Spring Boot app sign in with a fingerprint, their face or a security key: settings, forms, messages and your own code."
---

# Passkeys

With a passkey users sign in with a fingerprint, their face, the PIN of their device or a security key, and type neither a name nor a password. Nobody can guess one, and a copy of your page on another domain gets nothing.

The [sign-in starter](/users/) has them once the app names its domain:

```yaml
atscript.auth.passkeys:
  rp-id: shop.example
  origins: https://shop.example
```

| Property | Default | Meaning |
| --- | --- | --- |
| `rp-id` | none: no passkeys | the domain they are made for, without `https://` and port. It covers its subdomains too |
| `origins` | `https://` and the `rp-id` | the addresses of the pages with the forms, each exactly as the browser shows it, with its port. Several are separated by commas |
| `rp-name` | `atscript.auth.issuer` | the name of the app, which some browsers show |

::: warning Choose the domain once
Every passkey is bound to its `rp-id`. With another one, all of them stop working. If pages move between subdomains, take the domain above them: `shop.example`, and not `login.shop.example`.
:::

While you develop: `rp-id: localhost` and `origins: http://localhost:5173`. Browsers make passkeys only for HTTPS and `localhost`.

## The page

Add the component `AsPasskey` to those of the [form](/users/#the-page):

```ts
import { AsConsentArray, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders } from '@atscript/vue-aooth'

const components = { AsConsentArray, AsPasskey, AsPasswordRules, AsQrCode, AsSsoProviders }
```

Do so on every page with one of these forms, also that of invitations.

## What users can do

| Where | |
| --- | --- |
| The form to sign in | has the button "Sign in with a passkey", and the browser offers passkeys in the field for the name. A passkey is both factors: no password and no code are asked for |
| The second factor | a user who has signed in with their password can show a passkey instead of a code |
| `auth/add-mfa/flow` | adds and removes passkeys. A user can have up to 20. Removing one ends the other sessions of the user |
| Setting up a second factor | offers a passkey beside an authenticator app and codes |

A passkey is a second factor like the others: whoever has one is asked for a second factor after their password. If the app has its own `factors`, name `passkey` there:

```java
@Override
protected Factors factors(SignInState state) {
  return Factors.offered("passkey", "totp", "email");
}
```

Without the button in the sign-in form, passkeys are a second factor only:

```java
@Override
protected Alternatives alternatives(SignInState state) {
  return new Alternatives("/recover", "/signup", false, false);   // the last one is the passkey
}
```

## Offer one after signing in

Few users look for passkeys in their settings. Ask them after they have signed in with a password:

```java
@Override
protected boolean offersPasskey(SignInState state) {
  return !state.firstLogin();
}
```

It is asked only for a user who has none, and who has shown their second factor in this sign-in if they have one. After "Not now" the same browser is not asked for 30 days.

## Tell the user

When a passkey is added, `deliver` gets a [message](/users/sign-in#messages) of kind `PASSKEY_ADDED`, to the address of the user. Send it: if it was not them, somebody else can sign in now.

```java
case PASSKEY_ADDED -> "The passkey \"" + message.device() + "\" was added to your account. If that was not you, remove it.";
```

`message.device()` is the name of the passkey. It is free text of whoever added it: show it in quotes, and escape it in HTML.

## In your own code

The bean `Passkeys<AppUser>` is there for pages of your own, as a list in the profile:

```java
@RestController
@RequestMapping("/api/my/passkeys")
class PasskeyController {
  private final Passkeys<AppUser> passkeys;

  PasskeyController(Passkeys<AppUser> passkeys) {
    this.passkeys = passkeys;
  }

  @GetMapping
  List<Passkey> list(@AuthenticationPrincipal Session me) {
    return passkeys.of(me.userId());
  }

  @PatchMapping("/{id}")
  void rename(@AuthenticationPrincipal Session me, @PathVariable("id") String id, @RequestParam("name") String name) {
    passkeys.rename(me.userId(), id, name);
  }
}
```

A `Passkey` has its `id`, `name`, `createdAt`, `lastUsedAt` and whether it is `synced` between devices. Leave adding and removing to the forms: they ask who the user is first.

An administrator can take the passkeys of a user who has lost a device: `passkeys.remove(id, passkeyId)`, then `sessions.revokeAll(id)`. The last passkey of a user without a password of their own stays, with a `UserException` of type `LAST_SIGN_IN_METHOD`.

## Several servers

Each answer of a browser is good once. That is counted by the bean of type [`Counters`](/users/production#count-for-several-servers): with more than one server, declare one that counts for all.

## Together with a TypeScript server

A Java server and one with `@aooth/auth-moost` on the same table take each other's passkeys. Both need the same `rp-id`, and each the origins of its own pages.

## When one is refused

The user reads only that the passkey was not accepted. The reason is in the log of the server:

| `reason` | Usually |
| --- | --- |
| `origin` | the page is not in `origins`: compare the port, and `http` with `https` |
| `rp-id` | the passkey was made for another `rp-id` |
| `unknown` | it was removed from the account, and the device of the user still has it |
| `user-verified` | the device did not ask for a fingerprint, face or PIN |
| `cross-origin` | the form is in a frame of another site |

The line in the log starts with "A passkey was refused". `PASSKEY_EXPIRED` there is an answer that came late, or a second time. A form to sign in is good for an hour, others for ten minutes.

## See also

- [Signing in](/users/sign-in)
- [Recovery codes](/users/recovery-codes), for a lost device
- [Before going live](/users/production)
- [All settings](/reference/settings#passkeys)
