# assistants (MCP tools)

`dev.atscript:atscript-mcp-spring-boot-starter` brings the MCP server of Spring AI (`spring.ai.mcp.server.*`, address `/mcp`). A tool is a method of a Spring bean with `@AtTool` (`dev.atscript.mcp.spring`).

```java
@Component
@ArbacResource("animals")
class AnimalTools {
  @AtTool(value = "find_animals", readOnly = true)
  @ArbacAction("query")
  FoundAnimals find(FindAnimals input, Grant grant) { … }
}
```

| # | Rule |
| --- | --- |
| 1 | Parameters: at most one generated record (the input, already checked) and, with the roles starter, a `Grant`. Nothing else, or the app does not start. |
| 2 | Name, title and description come from `@AtTool`, else from the method, `@meta.label` and `@meta.description` of the input model. Put `@meta.description` on fields: the assistant reads it. |
| 3 | Return a generated record: the assistant learns its schema. A record that does not fit its model is answered with `Internal error`. |
| 4 | Never return a whole table: take a `limit`, return the rows and the total. |
| 5 | `/mcp` is open until Spring Security closes it. Roles decide only about tools with `@ArbacResource` or `@ArbacAction`. |
| 6 | `Rows` reaches all rows. For those of the user: `access.rows(rows, grant)`. |
| 7 | `throw new ToolException(code, message, data)` for the assistant. `RequestException`, `ResponseStatusException` below 500 and `ValidationException` are told too; any other exception is `Internal error` and in the log. |
| 8 | `spring.ai.mcp.server.protocol`: `STATELESS` (clients until 2025-11-25), `STREAMABLE` (the same with sessions), `MODERN` (from 2026-07-28 on). One per app. `type` stays `SYNC`. |
| 9 | Prompts and resources: `@McpPrompt`, `@McpResource` of Spring AI. Without any of its annotations it warns `No tool methods found` at the start; that is not about `@AtTool`. `spring.ai.mcp.server.annotation-scanner.enabled=false` turns its search off. |

See also: [roles.md](roles.md), [rows.md](rows.md), https://java.atscript.dev/assistants/
