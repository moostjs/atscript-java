# Atscript for Java

One [Atscript](https://atscript.dev) model gives a Spring Boot application its Java records, its validation, its database access and the HTTP endpoints that the Atscript tables and forms in the browser use. The answers are the same as those of a TypeScript server, so the same UI works with both.

```atscript
@db.table 'products'
export interface Product {
    @meta.id
    @db.default.increment
    id: number.int

    @meta.label 'Name'
    @expect.minLength 2, 'Give at least two letters'
    name: string.required

    @meta.label 'Price'
    price: decimal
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

That controller reads, filters, sorts, searches, inserts, changes and removes products, and tells the UI how to show them.

## What there is

| Artifact | For |
| --- | --- |
| `dev.atscript:atscript-spring-boot-starter` | controllers for tables, lists, actions and saved table presets; JSON Schema and OpenAPI |
| `dev.atscript:atscript-arbac-spring-boot-starter` | roles that decide which rows, fields, relations and actions a user has |
| `dev.atscript:atscript-auth-spring-boot-starter` | users who sign in: passwords, second factors, passkeys, recovery codes, recovery, sign-up and invitations, for the forms of `@atscript/vue-aooth` |
| `dev.atscript:atscript-workflow-spring-boot-starter` | workflows: forms in several steps, for `<AsWfForm>` of `@atscript/vue-wf` |
| `dev.atscript:atscript-mcp-spring-boot-starter` | tools for AI assistants (MCP): methods marked `@AtTool`, on the server of Spring AI |
| `dev.atscript` (Gradle), `dev.atscript:atscript-maven-plugin` | generating the Java classes from the models |
| `@atscript/java` (npm) | the generator the two plugins run |

It needs Java 17, Spring Boot 4 and, for the build, Node 22, which the build can fetch by itself. Tables can be in PostgreSQL, MySQL, MariaDB, SQL Server, SQLite or MongoDB; `asc db sync` creates and changes them.

## Demo

[Teahouse](https://github.com/moostjs/atscript-java-demo) is a whole application to run and to read: tables, forms, roles, sign-in and an order that waits for approval. `./gradlew bootRun` starts it, and a JDK is all it needs.

## Start

[`example/`](example) is a small complete application, with SQLite and a Vue table:

```sh
cd example
gradle syncDatabase bootRun    # with Maven: mvn package frontend:npx@sync-database spring-boot:run
```

You need a JDK and Gradle or Maven. The build fetches Node, on which the Atscript tools run, by itself. For the web page, run `gradle client` (`mvn frontend:npm@client`) in a second terminal and open http://localhost:5173.

The documentation is at [java.atscript.dev](https://java.atscript.dev).

## AI agent skill

A short reference for coding agents (Claude Code, Cursor, Codex and others) that build an application with these libraries:

```sh
npx skills add moostjs/atscript-java
```

## Working on this repository

```sh
pnpm install
./gradlew build
```

The TypeScript packages decide how things behave: `conformance/` records what they answer, and the Java tests compare. `pnpm corpus` records again. The build needs no database, and so leaves out what only MySQL and MongoDB can show: `node conformance/live.ts <address>` compares with a real PostgreSQL, MySQL or MongoDB, and `node as-test/run.ts` runs the HTTP tests that both servers share. `node scripts/try-example.mjs <empty directory>` builds the example with nothing but what would be published. What comes next is in [PLAN.md](PLAN.md).
