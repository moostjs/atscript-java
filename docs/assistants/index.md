---
outline: deep
description: "Offer methods of a Spring Boot app to AI assistants as MCP tools: an Atscript model describes and checks the input, and roles decide who may call them."
---

# Tools for AI Assistants

An AI assistant such as Claude or ChatGPT can call functions of your app: find an order, book an appointment. Such a function is a **tool**, and the protocol for it is MCP, the Model Context Protocol. With this starter a tool is a Java method. An Atscript model tells the assistant what to send, and checks what arrives.

It works on top of the MCP server of [Spring AI](https://docs.spring.io/spring-ai/reference/), which the starter brings along.

## Setup

```kotlin
dependencies {
  implementation("dev.atscript:atscript-mcp-spring-boot-starter:0.1.4")
}
```

```properties
spring.ai.mcp.server.name=Vet practice
spring.ai.mcp.server.protocol=STATELESS
```

The tools are served at `/mcp`.

## The first tool

The model. The assistant reads the label and the descriptions:

```atscript
@meta.label 'Find animals'
@meta.description 'Finds the animals of one owner, the youngest first.'
export interface FindAnimals {
    @meta.description 'The number on the card of the owner'
    ownerId: number.int
    @expect.min 1
    @expect.max 50
    limit?: number.int
}

export interface FoundAnimals {
    rows: Animal[]
    total: number.int
}
```

`Animal` is a table of the app, with the fields `ownerId` and `born`. The tool is a method of any Spring bean:

```java
@Component
class AnimalTools {
  private final Rows<Animal> animals;

  AnimalTools(Database database) {
    this.animals = Rows.of(Animal.TYPE, database);
  }

  @AtTool(value = "find_animals", readOnly = true)
  FoundAnimals find(FindAnimals input) {
    Map<String, Object> theirs = Map.of("ownerId", input.ownerId());
    long limit = input.limit() == null ? 20 : input.limit();
    return new FoundAnimals(
        animals.find(theirs, Take.first(limit).byDescending("born")), animals.count(theirs));
  }
}
```

Add the address to an assistant, for example to Claude Code:

```bash
claude mcp add --transport http vet http://localhost:8080/mcp
```

::: warning Everybody can call this address
Close it before you go live: see [Who may call it](#who-may-call-it).
:::

## Describe a tool

The assistant chooses a tool by its description. Write what the tool does and when to use it.

| | From |
| --- | --- |
| name | the value of `@AtTool`, else the name of the method |
| title | `title`, else `@meta.label` of the input model |
| description | `description`, else `@meta.description` of the input model |
| input | the generated record the method takes. Without one the tool has no input |
| output | the generated record the method returns |

Hints tell the assistant how careful to be. They protect nothing.

| Hint | Default | Meaning |
| --- | --- | --- |
| `readOnly` | `false` | the tool changes nothing |
| `destructive` | `true` | it may delete or overwrite something. Set it to `false` for a tool that only adds |
| `idempotent` | `false` | a second call with the same input changes nothing more |
| `openWorld` | `true` | it reaches the world outside of your app, for example the web |

## What a tool returns

- **A generated record**: the assistant learns its schema and gets the data as JSON. A record that does not fit its model, for example because a required field is null, is not sent: the assistant reads `Internal error`, and your log names the fields. Nor may it be `null`: when nothing was found, throw a `ToolException` or return a record that says so.
- **A text**, or nothing.
- **Any other object or list**, as Jackson writes it. The assistant learns no schema then.

**Never return a whole list.** It works with ten rows and stops when the table has grown: the rows fill up what the model can read. Take a `limit` and return the total too, as above.

## Who may call it

Three checks, one after the other:

**1. The address**, with Spring Security like any other. Without a sign-in the answer is 401 and no tool runs:

```java
http.authorizeHttpRequests(all -> all.requestMatchers("/mcp").authenticated());
```

How an assistant signs in over OAuth is described by [MCP Security](https://docs.spring.io/spring-ai/reference/mcp/security.html). A tool runs as the user of the request: `SecurityContextHolder` and `@Transactional` work as in a controller.

**2. The tool.** With the [roles starter](/access/) a tool has a resource and an action, as [an endpoint of your own](/access/endpoints):

```java
@Component
@ArbacResource("animals")
class AnimalTools {
  @AtTool(value = "delete_animal", description = "Deletes an animal for good.")
  @ArbacAction("remove")
  void delete(AnimalId input) { … }
}
```

As for an endpoint, roles do not decide about a tool without these annotations. `@PreAuthorize` of Spring Security works as well; the method has to be `public` for it.

**3. The rows.** `Rows` reaches all rows of a table. Let the tool take a `Grant`, and it reaches those the user may see:

```java
@AtTool(value = "find_animals", readOnly = true)
@ArbacAction("query")
FoundAnimals find(FindAnimals input, Grant grant) {
  Rows<Animal> mine = access.rows(animals, grant); // access: CurrentAccess<?>
  …
}
```

A tool the user may not call is still in the list. The assistant reads why it was refused.

## Errors

| What happens | The assistant reads |
| --- | --- |
| The input does not fit the model | which field is wrong and why |
| `ToolException` | its code, message and data |
| An error of a table, such as a conflict or a refused right | its code and message |
| `ResponseStatusException` with a status below 500 | its reason |
| Any other exception | `Internal error`. The exception is in your log |

A good error says what to do next:

```java
throw new ToolException("DAY_FULL", "The day is full", Map.of("next", "2027-01-04"));
```

## Which protocol

One address speaks one form of the protocol. Set `spring.ai.mcp.server.protocol` to the one your assistants know:

| Value | For clients of |
| --- | --- |
| `STATELESS` | the protocol until 2025-11-25, without sessions |
| `STREAMABLE` | the same, with sessions: requests of one client have to reach the same server |
| `MODERN` | the protocol from 2026-07-28 on |

Take `STATELESS` if you are not sure: clients that know the newer form as well usually fall back to it. The tools are the same with each. `spring.ai.mcp.server.type` has to stay `SYNC`, as it is by default.

Prompts and resources have no Atscript model. Write them with [`@McpPrompt` and `@McpResource`](https://docs.spring.io/spring-ai/reference/mcp/annotations/server.html) of Spring AI: they are served at the same address, and so are its own `@McpTool` methods.

::: tip "No tool methods found" in the log
Spring AI looks for its own annotations when the app starts, and warns about each kind it does not find. Your `@AtTool` methods are there all the same. If you use none of its annotations, turn the search off:

```properties
spring.ai.mcp.server.annotation-scanner.enabled=false
```
:::

## See also

- [Records and Validation](/models/)
- [Tables in Your Own Code](/tables/rows)
- [Protect Your Own Endpoints](/access/endpoints)
