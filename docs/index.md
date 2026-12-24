---
layout: home

hero:
  name: Atscript for Java
  text: One model from the browser to the database
  tagline: Write an .as model once. Spring Boot gets records, validation, tables and REST endpoints; the Atscript tables and forms in the browser work with them as they are.
  actions:
    - theme: brand
      text: Quick Start
      link: /guide/quick-start
    - theme: alt
      text: See the demo
      link: /guide/demo
    - theme: alt
      text: What it is
      link: /guide/

features:
  - title: Java records with validation
    details: Each interface becomes a record. Bodies are checked while they are read, and errors land beside the right field of the form.
    link: /models/
  - title: A table in one small class
    details: Extend AtTableController to read, filter, sort, search, total and write a table, with its related rows.
    link: /tables/
  - title: Roles for rows and fields
    details: Say what a role may see and do. Rows, fields, buttons and filters follow, on the server and in the UI.
    link: /access/
  - title: Forms in several steps
    details: Sign-ups, orders and approvals that wait for an answer or for a link in an email. Each step is a Java method.
    link: /workflows/
  - title: Four databases
    details: PostgreSQL, MySQL, SQLite and MongoDB, with the same models and the same answers.
    link: /tables/databases
  - title: The same as in TypeScript
    details: A Java and a TypeScript server answer a client in the same way, and can share models and a database.
    link: /guide/
  - title: OpenAPI without extra work
    details: Models and tables describe themselves, with labels, limits and unions.
    link: /models/openapi
---
