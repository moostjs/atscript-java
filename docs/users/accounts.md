---
outline: deep
---

# Recovery, Sign-Up and Invitations

Users without a password, or with one they forgot, get in by a code or a link. All of this is in the app's `AtSignIn` bean, see the [overview](/users/). Signing up and inviting are off until the app allows them.

## Pages for links

A link goes to a page of the app that shows the form of the workflow and passes on the parameter `wfs`:

```yaml
atscript.auth.links:
  login: https://shop.example/login
  recovery: https://shop.example/recover
  invitation: https://shop.example/invitation
  time: 15m
  invitation-time: 7d
```

- Only the pages in use are needed. Without one, asking for such a link fails with an exception that names the property.
- A user gets 10 links to sign in with an hour, and as many for a forgotten password (`atscript.auth.links.sent`); up to three times as many when they are asked for from different places.
- Opening a link does not use it up, as mail programs open links to check them. The button on the page does, which sends `{"formData": {"confirmed": "yes"}}`, or for an invitation the new password.

## A forgotten password

```java
@Override
protected RecoveryWay recovery(SignInState state) {
  return RecoveryWay.CHOICE;
}
```

| | |
| --- | --- |
| `RecoveryWay.CODE` | a code by email (the default) |
| `RecoveryWay.LINK` | a link by email |
| `RecoveryWay.CHOICE` | the user chooses |

A new password ends all sessions of the user. Then:

| Method | Default | |
| --- | --- | --- |
| `recoversByFactor` | no | the code goes to the confirmed second factor and not to the address that was typed: for users who sign in with a name |
| `recoveryUnlocks` | no | a new password also ends a lock |
| `signsInAfterRecovery` | no | the user is signed in at once. Those who owe more than a password, as a second factor, still go to the sign-in form |
| `afterRecovery` | | called when it is done |

Whoever asks is told the same whether the account exists or not. For that reason these messages are sent in the background: `deliver` runs in another thread, without the request, and its errors go to the log. An app with a queue for messages overrides `later`.

To show the button in the sign-in form, return the page from `alternatives`:

```java
@Override
protected Alternatives alternatives(SignInState state) {
  return new Alternatives("/recover", "/signup", true);
}
```

The third value offers a link to sign in with, instead of a password. It goes to an address the user has shown to be theirs, and stands for the password only: a second factor is still asked for. With `atscript.auth.links.same-browser: true` it works only in the browser that asked for it.

## Sign-up

```java
@Override
protected boolean takesSignUps(SignInState state) {
  return true;
}

@Override
protected Map<String, Object> newUser(SignInState state) {
  return Map.of("roles", List.of("customer"));
}
```

Someone types an address, gets a code there, and chooses a password. Their name for signing in is the address. `newUser` has the other fields of the new row. Who has an account already learns that only with the code, when the address is theirs.

The new user is signed in at once. If `factors` requires a second factor, they are sent to the sign-in page instead, and set it up there. `firstLogin` can ask for more, and `afterSignUp` is called at the end.

### Signing up with a username

```java
@Override
protected boolean signsUpWithUsername(SignInState state) {
  return true;
}
```

The form then asks for a username too, and the account gets that name. The address goes to the field with `@aooth.user.email`, so the user can sign in with either. In `newUser`, `state.username()` is the name, or null when it is the address itself.

- A name has no spaces, and is neither the email address of someone else nor a phone number that starts with `+`.
- A name that is taken is refused in the form. The form says nothing about addresses: who types their own address as the name is not told that it has an account.
- If someone else takes the name before the code is typed, the user is asked for another one and goes on.
- A sign-up that was not finished goes on with the same account, and the name chosen last.
- A form of the app's own for `SignInForm.SIGN_UP` is used here too. It needs a field `username`.

::: tip
Give the model a field with `@aooth.user.email`. Without one, the user cannot sign in with their address or recover their password with it, and can sign up again with the same address.
:::

## Invitations

```java
@Override
protected boolean mayInvite(SignInState state, Session by) {
  return isAdmin(by.userId());
}

@Override
protected List<String> rolesToGive(SignInState state, Session by) {
  return List.of("editor", "viewer");
}
```

Nobody may invite others until `mayInvite` says so. It is asked at the start and again when the form is sent, and so is `rolesToGive`. The form works only for the user who opened it. `by` can also be a token of another kind, such as one for scripts: look at `by.kind()` if only people may.

A user who may invite others fills in the form of `auth/invite/start`. The new user is stored, not active yet, and gets a link of kind `INVITATION`. There they choose a password and, if `factors` says so, a second factor.

::: warning
Return only roles this user may give. Otherwise an editor could invite an admin.
:::

Without `rolesToGive` nobody can choose a role. An app can give roles itself, in `newUser`; `rolesToGive` does not limit those. With `rolesToGive`, an invitation can be sent again only by a user who may give all roles it has, so name the roles of `newUser` there too. Without `rolesToGive`, only whoever invited someone first can send that invitation again, or a user whose own invitation would get the same roles from `newUser`. If someone is invited anew and `newUser` gives roles, these take the place of the old ones.

| Method | Default | |
| --- | --- | --- |
| `newUser` | nothing | more fields of the new user. `state.email()` and `state.roles()` are what was filled in; the chosen roles go to the field `roles` |
| `returnsInvitations` | no | the link is shown to who invites, to hand it over, and no message is sent. It does not confirm the address |
| `invitesAgain` | yes | someone invited already gets another link, and the older one is good no more |
| `choosesUsername` | no | the new user chooses a name to sign in with; otherwise it is their address. The address goes to the field with `@aooth.user.email` |
| `signsInAfterInvitation` | yes | the new user is signed in at once |
| `afterInvitation` | | called when an invitation was accepted |

An app with tenants lets nobody take over the invitation of another one:

```java
@Override
protected boolean invitesAgain(SignInState state, Session by, User<AppUser> invited, boolean same) {
  return tenantOf(invited.invitedBy()).equals(tenantOf(by.userId()));
}
```

`users.revokeInvitation(id)` takes an invitation back and removes the user.

## See also

- [Signing in](/users/sign-in)
- [Before going live](/users/production)
- [All settings](/reference/settings#links)
