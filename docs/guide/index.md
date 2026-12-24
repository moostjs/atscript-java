---
outline: deep
---

# Overview

[Atscript](https://atscript.dev) describes data once, in `.as` files: its shape, its labels, its limits, and how it is stored. Atscript for Java brings such models to Spring Boot. The browser side stays as it is: `@atscript/db-client` and the [Atscript UI](https://ui.atscript.dev) tables and forms work with a Java server as they do with a TypeScript one.

## How it works

1. You write models in `.as` files.
2. The build generates Java records from them, with a Gradle or a Maven plugin.
3. `asc db sync` creates the tables, and changes them when the models change.
4. A controller of a few lines serves a table. The UI asks it for `/meta` and knows the rest.

```atscript
@db.table 'products'
export interface Product {
    @meta.id
    @db.default.increment
    id: number.int

    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    name: string.required
}
```

```java
@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  ProductController(Database database) {
    super(Product.TYPE, database);
  }
}
```

## What there is

| Artifact | For |
| --- | --- |
| `dev.atscript:atscript-spring-boot-starter` | controllers, validation, actions, JSON Schema and OpenAPI |
| `dev.atscript:atscript-arbac-spring-boot-starter` | [roles](/access/) that decide what each user may see and do |
| `dev.atscript:atscript-workflow-spring-boot-starter` | [workflows](/workflows/), as forms in several steps |
| `dev.atscript:atscript-db` | tables without Spring |
| `dev.atscript:atscript-runtime` | types, validation and JSON alone |
| `dev.atscript` for Gradle, `atscript-maven-plugin` | [generating the classes](/guide/setup) |

## What you need

- Java 17 or later, and Spring Boot 4 with Spring MVC.
- Node 22 or later for the build. The running application needs no Node.

## What stays in Node

- **Generating the classes** is a step of the build.
- **Creating and changing tables**: `asc db sync` works from the same `atscript.config`. The Java application never changes a schema.

## What each part covers

- [Quick Start](/guide/quick-start): from an empty folder to a table in the browser.
- [Setup](/guide/setup): the config, Gradle, Maven, models from npm packages.
- [Models](/models/): generated records, validation, metadata, translations; [JSON Schema and OpenAPI](/models/openapi).
- [Tables](/tables/): controllers, actions, presets, your own code, databases.
- [Workflows](/workflows/): forms in several steps, and links that go on with them.
- [Access Control](/access/): roles, scopes, rules by hand, signing in.

The language itself, with all its types and annotations, is described at [atscript.dev](https://atscript.dev); what the `@db.*` annotations mean at [db.atscript.dev](https://db.atscript.dev).
