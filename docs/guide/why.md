---
outline: deep
description: Which problem Atscript for Java solves in a Spring Boot application, when to choose it and when not to.
---

# Why Atscript for Java

A field such as the price of a product is written down many times: as a column, in an entity, in a DTO, as a validation annotation, in the API description, and again in the form and the table of the browser. When its limit changes, each of these places has to follow.

With Atscript you change one line of the [model](/guide/quick-start#_2-the-model). The record, the check of requests, the table, the endpoints and the web page follow from it.

## What is different

- **The same rules on both sides.** The browser checks a form with the rules of the model, and the server checks them again. The messages and codes are the same.
- **Endpoints without a query for each screen.** A [controller](/tables/controllers) of a few lines filters, sorts, searches, pages and sums up. Clients ask for what they need.
- **The web page asks the server.** `/meta` tells it the columns, labels and buttons, and only those this user may see. [Roles](/access/) are written once, on the server.
- **No migration files.** `asc db sync` compares the models with the database and shows [what it would change](/guide/node#the-commands) before it does.
- **Six databases.** The same models and requests work on [PostgreSQL, MySQL, MariaDB, SQL Server, SQLite and MongoDB](/tables/databases).
- **Java or TypeScript.** A server in TypeScript answers in the same way. Both can share models, a database and the web page.

It is an ordinary library. Your other controllers, Spring Security and Spring Data stay as they are, and can work beside it in the same application.

## When to choose it

- Your application has many tables that people search, fill in and correct: a back office, an admin area, an internal tool.
- You write the web page too, with Vue or React, or a team that works in TypeScript does.
- Users have different rights to rows and fields.

## When not to

- **You want objects that load and save themselves.** There is no session and no lazy loading: you name the related rows, and call `update`. Choose JPA with Hibernate for that.
- **Your work is mostly your own SQL.** [`Rows`](/tables/rows) takes filters, not SQL. Use `JdbcClient` beside it for a report, or alone when that is most of the application.
- **You start from a large existing database.** No command makes models from its tables. You write them by hand.
- **You need a history of changes to the database, with a way back.** `asc db sync` knows the model and the database, and no steps between them.
- **You use WebFlux, or Spring Boot 3.** The starters are for Spring MVC on Spring Boot 4.
- **Nothing but Java may run in your build.** The models are read by a program on Node. The build [fetches it by itself](/guide/node), or you [commit the generated classes](/guide/setup#building-where-there-is-no-node).
- **You want a big community.** Atscript is a small project, and you will find few answers and courses.

## Next

- [Run the demo](/guide/demo) to see a whole application
- [Quick Start](/guide/quick-start): from an empty folder to a table in the browser
- [Core Concepts](/guide/concepts): the words these pages use
