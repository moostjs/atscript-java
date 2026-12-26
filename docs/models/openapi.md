---
outline: deep
---

# JSON Schema and OpenAPI

A Spring Boot app with springdoc describes its Atscript models and tables in its OpenAPI document, with no configuration: add springdoc, and `/v3/api-docs` and Swagger UI show every field with its label and constraints.

## Turning on OpenAPI

```kotlin
implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.3.0")
```

The descriptions need OpenAPI 3.1, which springdoc makes by default. With `springdoc.api-docs.version=openapi_3_0` they are switched off, and springdoc describes only what it knows by itself.

## What is described

- **Endpoints of your own** that take or return generated records: the record is described by the JSON Schema of its Atscript type, with minimum, maximum, pattern, enum values and unions.
- **Table controllers**: reading and writing endpoints with their query controls, bodies, answers and errors. Only what a table has is listed: `/geo` needs a geo index, `$search` something to search.
- **List controllers**: their reading endpoints.
- **Actions**: a method with `@AtAction` has its label as summary and a body of `ids`, `input` and, with `queryTarget`, `query`.

## Schemas of a table

| Component | Is |
| --- | --- |
| `Customer.Row` | a row as it is read; nothing is required, as `$select` may leave fields out |
| `Customer.Input` | a new row; fields the server fills in are not required |
| `Customer.Related` | a new related row, or an existing one named by its key |
| `Customer.Patch` | changes, with operators such as `$inc` |

For the model `Customer` of [Records and validation](/models/#from-a-model-to-a-record), as a table that counts the ids up and has `basic` as the default level, `Customer.Input` in `/v3/api-docs` is:

```json
{
  "type": "object",
  "properties": {
    "id": { "type": "integer" },
    "name": { "type": "string", "minLength": 2, "title": "Name" },
    "email": { "type": "string", "pattern": "^[^\\s@]+@[^\\s@][^\\s@.]*\\.[^\\s@]+$" },
    "city": { "type": ["string", "null"] },
    "level": { "type": "string", "enum": ["basic", "gold"] }
  },
  "required": ["email", "name"]
}
```

`@meta.default` is the `default` of a field in `Input`, from `@atscript/typescript` 0.2.63 on. It tells tools and people what is usual: the server does not fill it in. For that there is `@db.default`.

`@db.writeOnly` fields are missing in `Row`. The document is one for all users: it does not regard the [rules](/access/rules) of a request, so it also names fields a rule hides from some.

## JSON Schema without Spring

```java
Map<String, Object> schema = Booking.TYPE.node().jsonSchema();
```

The schema is complete, with the types it refers to in `$defs`. It is the one `buildJsonSchema` of `@atscript/typescript` gives for the type. `TableSchemas.of(AtTable.of(Customer.TYPE.node()))` gives the four schemas of a table.

## See also

- [Generated records and validation](/models/)
- [Table controllers](/tables/controllers)
