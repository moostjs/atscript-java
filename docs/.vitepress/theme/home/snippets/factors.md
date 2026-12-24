```java:no-line-numbers
@Override
protected Factors factors(SignInState state) {
  return isAdmin(state.userId())
      ? Factors.required("totp")
      : Factors.offered("totp", "email", "sms");
}
```
