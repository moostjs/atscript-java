---
outline: deep
---

# What Is Atscript for Java

In a usual Spring Boot application the same thing is written down many times: an entity, a DTO, Bean Validation annotations, a controller, an OpenAPI description, and then once more in the browser, as form fields and table columns. Each change has to reach all of them.

With [Atscript](https://atscript.dev) you write it once, in an `.as` file: the fields, their labels, their limits, and how they are stored. From that file a Spring Boot application gets:

- **Java records** that check themselves when a request is read,
- **REST endpoints** that read, filter, sort, search and write a table, from a controller of a few lines,
- **tables and forms in the browser**, which ask the server for the labels, columns and rules. This part is optional; any other client can use the endpoints.

## A first look

The model is a text file beside your Java code:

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

The build makes the record `Product` of it, and this class serves the table:

```java
@RestController
@RequestMapping("/api/products")
class ProductController extends AtTableController<Product> {
  ProductController(Database database) {
    super(Product.TYPE, database);
  }
}
```

A client can now ask for `/api/products/query?name~=/^as/i&$sort=name`, post a new product, and get a readable answer when its name is too short.

To see all of it at work, [run the demo](/guide/demo): one command, and a JDK is all it needs.

## How it works

1. You write models in `.as` files, in `src/main/atscript`.
2. A Gradle or Maven plugin generates Java records from them before your code is compiled, as it is done for Protocol Buffers or OpenAPI.
3. A command creates the tables in the database, and changes them when the models change. It does what you would use Flyway or Liquibase for, without scripts for each step.
4. Your application runs as any other Spring Boot application, from one jar.

## What you need

- Java 17 or later, and Spring Boot 4 with Spring MVC.
- PostgreSQL, MySQL, MariaDB, SQL Server, SQLite or MongoDB.

That is all you have to install. The tools that read `.as` files run on Node, a program for JavaScript. The build can fetch it into the project folder by itself, and the finished application does not need it. [Node and npm for Java Developers](/guide/node) explains the little there is to know.

## What there is

The libraries are in Maven Central:

| Artifact | For |
| --- | --- |
| `dev.atscript:atscript-spring-boot-starter` | controllers, validation, actions, JSON Schema and OpenAPI |
| `dev.atscript:atscript-arbac-spring-boot-starter` | [roles](/access/) that decide what each user may see and do |
| `dev.atscript:atscript-workflow-spring-boot-starter` | [workflows](/workflows/), as forms in several steps |
| `dev.atscript:atscript-mcp-spring-boot-starter` | [tools for AI assistants](/assistants/), over MCP |
| `dev.atscript:atscript-auth-spring-boot-starter` | [users who sign in](/users/), with passwords, second factors, passkeys and invitations |
| `dev.atscript:atscript-db` | tables without Spring |
| `dev.atscript:atscript-runtime` | types, validation and JSON alone |
| `dev.atscript` for Gradle, `atscript-maven-plugin` | [generating the classes](/guide/setup) |

The tools for the build are in npm, the package registry of Node: `@atscript/java` generates the classes, and [a few more](/guide/node#the-packages) read the models and create the tables.

## What each part covers

- [Why Atscript for Java](/guide/why): when to choose it, and when not.
- [The Demo Application](/guide/demo): a whole application to run and to read.
- [Quick Start](/guide/quick-start): from an empty folder to a table in the browser.
- [Core Concepts](/guide/concepts): the words these pages use.
- [Node and npm for Java Developers](/guide/node): what the build uses them for, and what to commit.
- [Setup](/guide/setup): the config, Gradle, Maven, models from npm packages.
- [Models](/models/): generated records, validation, metadata, translations; [JSON Schema and OpenAPI](/models/openapi).
- [Tables](/tables/): controllers, actions, presets, your own code, databases.
- [Workflows](/workflows/): forms in several steps, and links that go on with them.
- [Users and Sign-In](/users/): passwords, second factors, passkeys, sign-up, invitations.
- [Access Control](/access/): roles, scopes, rules by hand, signing in.
- [Settings](/reference/settings): what can stand in `application.properties`.

The language itself, with all its types and annotations, is described at [atscript.dev](https://atscript.dev); what the `@db.*` annotations mean at [db.atscript.dev](https://db.atscript.dev). A server in TypeScript answers in the same way, so both can share models, a database and the browser side.
