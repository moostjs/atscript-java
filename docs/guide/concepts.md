---
outline: deep
description: The words the documentation of Atscript for Java uses, in a few sentences each.
---

# Core Concepts

The words the other pages use, in the order you meet them.

## Model

An `interface` in an `.as` file: the fields of something, their types, and what is to be known about them. It belongs to no language, so Java, TypeScript and the browser can share it. [atscript.dev](https://atscript.dev) describes the language.

```atscript
@db.table 'products'
export interface Product {
    @meta.id
    id: number.int
    @meta.label 'Name'
    name: string
    @expect.min 0
    stock: number.int
}
```

## Annotation

A line with `@` above a field or an interface. `@expect.min 0` is a limit, `@meta.label` a text for people, `@db.table` makes a table of the interface. Java code can [read them](/models/#metadata) at run time.

## Generated record

The build makes a Java record of each model, before your code is compiled. Its constant `TYPE` [checks, reads and describes](/models/) values, and is what you give to a controller. Nobody edits these files.

```java
Product product = Product.TYPE.parseJson(json);   // throws if the stock is negative
int length = product.name().length();
```

## Table controller

A Spring controller that extends `AtTableController` and names a record. It [serves the table](/tables/controllers) to clients: read, filter, sort, write. Methods you add to it can become buttons, which are called [actions](/tables/actions).

```java
@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  ProductController(Database database) {
    super(Product.TYPE, database);
  }
}
```

`GET /api/products/query?stock=0` then finds what is [sold out](/tables/requests).

## `/meta`

The endpoint of a table controller that describes the table: columns, labels, relations, what may be sorted, which buttons there are. The tables and forms of [Atscript UI](https://ui.atscript.dev) are built from it. It tells each user only what they may see.

## Rows

The way your own code [reads and changes a table](/tables/rows): `Rows.of(Product.TYPE, database)`. It checks what it stores as a controller does, but asks no roles.

```java
Rows<Product> products = Rows.of(Product.TYPE, database);
List<Product> soldOut = products.find(Map.of("stock", 0));
```

## Database sync

`asc db sync` creates the tables of the models, and changes them when a model changes. You or your deployment run it: the application itself never changes a table. The [commands](/guide/node#the-commands) are few.

## Roles and scopes

A role says what someone may do with a table; a scope limits it to some rows, fields and relations. With the [starter for roles](/access/) nothing is allowed until a role allows it. Without that starter and without [rules of your own](/access/rules), everyone who reaches a table controller may read and write everything.

```java
Role.<Staff>named("reader").use(Access.<Staff>to("Product").read())
```

More are under [Roles by example](/access/examples).

## Workflow

A form in several steps that can wait for minutes or days, such as an order that has to be approved. Each step is a Java method. [Signing in](/users/) is made of workflows too.

```java
Flow.of(Request.class).step("form").step("send").step("decide").step("save");
```

This one is from [an approval by email](/workflows/example).

## Next

- [Quick Start](/guide/quick-start)
- [Setup](/guide/setup)
