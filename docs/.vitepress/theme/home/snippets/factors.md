```java:no-line-numbers
@Override
protected Factors factors(SignInState state) {
  return isAdmin(state.userId())
      ? Factors.required("email") : Factors.none();
}

@Override
protected RecoveryWay recovery(SignInState state) {
  return RecoveryWay.LINK;
}
```
