```java:no-line-numbers parts
Role.<AppUser>named("admin").allow("**", "**")

Role.<AppUser>named("sales").use(
  Access.<AppUser>to("Product")
    .read(user -> Scope.ALL.without("cost"))
    .actions("open"))

Role.<AppUser>named("warehouse").use(
  Access.<AppUser>to("Product")
    .read(user -> Scope.ALL.without("cost", "price"))
    .actions("open", "restock"))
```
