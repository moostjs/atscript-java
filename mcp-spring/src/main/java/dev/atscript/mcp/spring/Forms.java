package dev.atscript.mcp.spring;

import io.modelcontextprotocol.modern.McpSchema.CallToolOutcome;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.List;

/** Tools and answers in the words of the protocol: those of July 2026, and those before. */
final class Forms {
  private Forms() {}

  static io.modelcontextprotocol.modern.McpSchema.Tool modern(Tool tool) {
    return io.modelcontextprotocol.modern.McpSchema.Tool.builder(tool.name, tool.inputSchema())
        .title(tool.title())
        .description(tool.description())
        .outputSchema(tool.outputSchema())
        .annotations(
            new io.modelcontextprotocol.modern.McpSchema.ToolAnnotations(
                null,
                tool.told.readOnly(),
                tool.told.destructive(),
                tool.told.idempotent(),
                tool.told.openWorld()))
        .build();
  }

  static CallToolOutcome modern(Tool.Answer answer) {
    var out = io.modelcontextprotocol.modern.McpSchema.CallToolResult.builder();
    for (String text : answer.texts()) {
      out.addContent(io.modelcontextprotocol.modern.McpSchema.TextContent.builder(text).build());
    }
    return out.structuredContent(answer.data()).isError(answer.error()).build();
  }

  static McpSchema.Tool earlier(Tool tool) {
    return McpSchema.Tool.builder(tool.name, tool.inputSchema())
        .title(tool.title())
        .description(tool.description())
        .outputSchema(tool.outputSchema())
        .annotations(
            new McpSchema.ToolAnnotations(
                null,
                tool.told.readOnly(),
                tool.told.destructive(),
                tool.told.idempotent(),
                tool.told.openWorld(),
                null))
        .build();
  }

  static McpSchema.CallToolResult earlier(Tool.Answer answer) {
    List<McpSchema.Content> texts =
        answer.texts().stream()
            .map(text -> (McpSchema.Content) McpSchema.TextContent.builder(text).build())
            .toList();
    return new McpSchema.CallToolResult(texts, answer.error(), answer.data(), null);
  }
}
