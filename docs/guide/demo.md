---
outline: deep
---

# The Demo Application

[Teahouse](https://github.com/moostjs/atscript-java-demo) is the back office of a small tea trader, made with Spring Boot and Atscript. It has tables, forms, three kinds of users, and an order that waits for approval. Run it to see what you get, and read it to see how little there is to write.

![The products, as someone in the warehouse sees them](/demo-products.png)

## Run it

You need a JDK, 17 or later, and nothing else:

```bash
git clone https://github.com/moostjs/atscript-java-demo.git
cd atscript-java-demo
./gradlew bootRun
```

With Maven it is `./mvnw spring-boot:run`. Open `http://localhost:8080`, and choose one of the three people on the page. The first start takes a minute or two, because the build fetches its tools.

## What it shows

| In the application | Read about it | Code |
| --- | --- | --- |
| A table with filters, sorting and search | [Table Controllers](/tables/controllers) | [`CategoryController`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/catalog/CategoryController.java) |
| Buttons that run Java methods, one with a form | [Actions](/tables/actions) | [`ProductController`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/catalog/ProductController.java) |
| Views that users save | [Saved Table Presets](/tables/presets) | [`PresetsController`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/web/PresetsController.java) |
| Everyone sees only their rows, fields and buttons | [Roles](/access/) | [`Roles`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/accounts/Roles.java) |
| An order in three steps; a large one waits for a link in an email | [Workflows](/workflows/) | [`NewOrder`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/orders/NewOrder.java) |
| Stock and orders, changed in one transaction | [Tables in Your Own Code](/tables/rows) | [`Orders`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/orders/Orders.java) |
| Signing in, forgotten passwords, invitations | [Users and Sign-In](/users/) | [`SignIn`](https://github.com/moostjs/atscript-java-demo/blob/main/src/main/java/com/example/teahouse/accounts/SignIn.java) |
| The API, described | [JSON Schema and OpenAPI](/models/openapi) | nothing to write |

Each page of the application names the files it is made of.

![A new order: the server says that there is not enough in stock](/demo-new-order.png)

## Change something

Give a product one more field, in `src/main/atscript/catalog.as`:

```atscript
@meta.label 'Best before'
bestBefore?: string.date
```

Start again. The record has it, and so do the column in the database, the API, the table and the form. The products you had are still there.

## See also

- [Quick Start](/guide/quick-start): the same from an empty folder, step by step
- [Before Going Live](/users/production): what a demo may leave out, and an application may not
