```java:no-line-numbers
@AtFlow("new")
Flow<Draft> flow() {
  return Flow.of(Draft.class)
      .step("customer")
      .loop(draft -> !draft.confirmed,
          again -> again.step("products").step("confirm"))
      .when(draft -> draft.needsApproval,
          large -> large.step("ask").step("approve"))
      .step("place");
}
```
