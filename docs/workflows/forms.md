---
outline: deep
---

# Workflow Forms and Actions

How a step gets its form, tells what is wrong with it, and handles buttons other than Submit. The [overview](/workflows/) has a whole workflow.

## An error only the server knows

The rules of the model are checked for you, in the browser and again on the server. For the rest, ask for the form again with an error:

```java
@AtStep("guest")
void guest(Stay stay, @StepInput GuestForm form, StepRun<Stay> run) {
  if (guests.exists(form.email())) {
    throw run.ask(GuestForm.class).error("email", "This guest is known already");
  }
  stay.email = form.email();
}
```

- `error(path, text)` puts the text at a field: `"address.city"` for one inside another. `error(text)` is about the form as a whole. Both can be called several times.
- What the user has filled in stays in the form.
- `throw` takes back what a `@Transactional` step has written, `return` lets it be stored. A step that returns it has the return type `Pause`.

::: warning Wrong passwords and codes
Return the pause where you count attempts. Thrown, it takes the count back as well:

```java
@AtStep("password")
@Transactional
public Pause password(Login login, @StepInput PasswordForm form, StepRun<Login> run) {
  if (!accounts.check(login.user, form.password())) {
    accounts.countFailure(login.user);
    return run.ask(PasswordForm.class).error("password", "Wrong password");
  }
  login.passed = true;
  return null;
}
```

Count per account, in a table. A count in the context begins at 0 with each new workflow.
:::

## What the client may know

The context stays on the server. A form names the values its client gets:

```atscript
@wf.context.pass 'name'
@ui.form.fn.title '(data, ctx) => `How long will ${ctx.name} stay?`'
export interface NightsForm { … }
```

The annotations `@ui.form.fn.*` hold a function. They need the package `@atscript/ui-fns`, with its plugin in `atscript.config.mjs` and one call in the browser: see [Dynamic Fields](https://ui.atscript.dev/forms/dynamic-fields#install-the-resolver).

Only `name` is sent, and only if the context has it. A field that is null is left out. Never name one that is a secret, such as a code the user is to enter.

`@StepInput` asks for the form before the method begins. To set something for the form first, ask yourself:

```java
@AtStep("nights")
void nights(Stay stay, StepRun<Stay> run) {
  stay.step = 2;
  NightsForm form = run.input(NightsForm.class);
  stay.nights = form.nights();
}
```

## Actions

A form can have buttons beside Submit:

```atscript
export interface CodeForm {
    code: string

    // comes alone
    @ui.form.action 'resend', 'Send a new code'
    resend: ui.action

    // brings what is filled in so far
    @wf.action.withData 'save'
    @ui.form.action 'save', 'Save for later'
    save: ui.action
}
```

The step takes a `FormInput` of the form, which tells what the user did:

```java
@AtStep("code")
void code(SignUp signUp, @StepInput FormInput<CodeForm> form, StepRun<SignUp> run) {
  if ("resend".equals(form.action())) {
    sendCode(signUp);
    throw run.ask(CodeForm.class);
  }
  if ("save".equals(form.action())) {
    signUp.draft = form.values();
    throw run.ask(CodeForm.class).error("Saved. You can go on later");
  }
  check(signUp, form.value().code());
}
```

| Method | Submit | Action alone | Action with data |
| --- | --- | --- | --- |
| `action()` | null | its name | its name |
| `value()` | the generated record | throws | throws |
| `values()` | all values, as a map | null | those filled in so far, checked |

With an action that brings data, fields that are still empty are no error: a missing one, an empty text, a box that is not ticked, a list with too few rows. They are in `values()` as they were sent, so check the form again before you use it as a whole.

An action the form does not have is refused, and so is one in a row of a list: the form could not tell which row. A step that takes the form itself, not a `FormInput`, refuses all of them: the user reads why in the form. A form with `@wf.action.withData` has to be taken as a `FormInput`, or the app does not start.

## Other languages

With a [`Translator`](/models/#messages-in-other-languages) bean, forms, errors and finish messages come in the language of the request. Texts are known by themselves: translate `"This guest is known already"`.

## See also

- [Workflows](/workflows/)
- [States and links](/workflows/states)
- [Form annotations](https://ui.atscript.dev/forms/)
