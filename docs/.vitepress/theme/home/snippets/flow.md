```java:no-line-numbers
@AtFlow("new")
Flow<Draft> flow() {
  return Flow.of(Draft.class)
      .step("customer")
      .step("products")
      .when(draft -> draft.needsApproval,
          large -> large.step("ask").step("approve"))
      .step("place");
}
```
