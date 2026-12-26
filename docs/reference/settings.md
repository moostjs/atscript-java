---
outline: deep
description: "All properties of the Atscript starters for Spring Boot: workflows, signing in, cookies, codes, devices, passkeys, recovery codes and links, with their defaults."
---

# Settings

What the starters read from `application.properties` or `application.yaml`. Times are written as `30s`, `15m`, `12h` or `7d`; a number without a unit is in milliseconds.

The starters for tables and for roles have no settings of their own. The address of the database is one of Spring Boot: see [Databases](/tables/databases).

## Workflows

Of the [workflow starter](/workflows/), which the sign-in starter brings along.

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.workflow.secret` | none | 64 hex digits, as `openssl rand -hex 32` makes them, the same on all servers. They encrypt the tokens of [workflows that wait](/workflows/states). Signing in needs it: without it the app does not start |
| `atscript.workflow.expires-after` | `1h` | how long a workflow with an encrypted token waits. For one in a table the bean says it |

## Signing in

Of the [sign-in starter](/users/).

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.login-url` | `/login` | the page with the sign-in form, where the other forms lead back to |
| `atscript.auth.issuer` | `spring.application.name` | the name of the app in authenticator apps |
| `atscript.auth.bearer` | `true` | whether `Authorization: Bearer` is taken beside the cookies, as programs send it |
| `atscript.auth.tokens-in-body` | `false` | whether signing in answers with the tokens as well, for programs without cookies. Scripts of a page could read them: leave it off for browsers |
| `atscript.auth.lockouts` | `alike` | what someone who tries passwords is told of a [locked account](/users/sign-in#passwords), see below |
| `atscript.auth.password-min-age` | none | how long a password has to stay before the user may change it |

| `lockouts` | Someone who tries passwords reads |
| --- | --- |
| `alike` | that the account is locked, after as many tries also for names that have no account: nobody learns which exist |
| `hidden` | that the name or the password is wrong |
| `told` | that the account is locked. Who tries names learns this way which exist |

## Cookies

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.cookie.name` | `aooth_session` | the cookie with the access token |
| `atscript.auth.cookie.refresh-name` | `aooth_refresh` | the cookie with the refresh token. It is sent only to the endpoint `refresh` |
| `atscript.auth.cookie.secure` | `true` | whether only HTTPS carries the cookies. Set it to `false` only to [develop with Safari](/users/production#checklist) |
| `atscript.auth.cookie.same-site` | `Lax` | `Lax`, `Strict` or `None` |
| `atscript.auth.cookie.domain` | none | for an app on several subdomains |
| `atscript.auth.cookie.persistent` | `false` | whether they stay when the browser is closed, for as long as the tokens are good |

`secure`, `same-site` and `domain` count for the cookies of [devices](#devices) too.

## Codes

The codes that are sent by email and text message.

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.codes.length` | `6` | how many digits, from 4 to 12 |
| `atscript.auth.codes.time` | `5m` | how long a code is good |
| `atscript.auth.codes.resend-after` | `60s` | how long it takes until another code or link can be asked for |
| `atscript.auth.codes.attempts` | `5` | how often one code can be tried |
| `atscript.auth.codes.wrong` | `10` | how many wrong codes one client may send for one address within `window` |
| `atscript.auth.codes.wrong-overall` | `100` | the same for all clients together |
| `atscript.auth.codes.sent` | `10` | how many codes are sent to one address within `window`. Up to three times as many when they are asked for from different places |
| `atscript.auth.codes.sent-to-user` | `10` | how many are sent to one user within an hour, whatever the address |
| `atscript.auth.codes.window` | `1h` | the time these are counted in |

With more than one server, these are counted for all only with a [bean of type `Counters`](/users/production#count-for-several-servers).

## Devices

The browsers users sign in from. They are known only when the `Users` have a [`deviceSecret`](/users/#the-beans).

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.devices.trusted-for` | `1d` | how long a [trusted browser](/users/sign-in#second-factors) needs no second factor |
| `atscript.auth.devices.same-address` | `false` | whether it needs one again when its IP address has changed |
| `atscript.auth.devices.seen-for` | `180d` | how long a browser is remembered after the last sign-in, for the message about a new device |
| `atscript.auth.devices.seen-most` | `5` | how many browsers are remembered of each user |
| `atscript.auth.devices.trusted-name` | `aooth_trusted_device` | the cookie of a trusted browser |
| `atscript.auth.devices.seen-name` | `aooth_trusted_device_seen` | the cookie of a browser that was seen before |

## Passkeys

[Signing in with a fingerprint, face or security key](/users/passkeys). There are none without `rp-id`.

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.passkeys.rp-id` | none | the domain passkeys are made for, such as `shop.example`. With another one, all there are stop working |
| `atscript.auth.passkeys.origins` | `https://` and the `rp-id` | the addresses of the pages with the forms, such as `https://shop.example`, separated by commas |
| `atscript.auth.passkeys.rp-name` | `atscript.auth.issuer` | the name of the app, which some browsers show |

## Recovery codes

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.recovery-codes` | `false` | whether users get ten [one-time codes](/users/recovery-codes) for the day when their second factor is lost |

## Links

The links that are sent by email. The first three are full addresses of [pages of the app](/users/accounts#pages-for-links), such as `https://shop.example/invitation`.

| Property | Default | Meaning |
| --- | --- | --- |
| `atscript.auth.links.login` | none | the page for a link to sign in with |
| `atscript.auth.links.recovery` | none | the page for a forgotten password |
| `atscript.auth.links.invitation` | none | the page for someone who is invited |
| `atscript.auth.links.time` | `15m` | how long links are good, except invitations |
| `atscript.auth.links.invitation-time` | `7d` | how long an invitation is good |
| `atscript.auth.links.sent` | `10` | how many links to sign in with, and how many for a forgotten password, one user gets within `codes.window`. Up to three times as many when they are asked for from different places |
| `atscript.auth.links.same-browser` | `false` | whether a link to sign in works only in the browser that asked for it |

## See also

- [Users and sign-in](/users/)
- [Before going live](/users/production)
- [Workflow states and links](/workflows/states)
