package dev.atscript.mcp.spring;

import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/** Clients of the protocol of July 2026. */
@SpringBootTest(
    classes = ToolsTest.App.class,
    properties = "spring.ai.mcp.server.protocol=MODERN",
    webEnvironment = WebEnvironment.RANDOM_PORT)
class ModernToolsTest extends ToolsTest {
  private static final String VERSION = "2026-07-28";

  @Override
  Map<String, Object> send(String user, String method, Map<String, Object> params) throws Exception {
    Map<String, Object> all = new LinkedHashMap<>(params);
    all.put(
        "_meta",
        Map.of(
            "io.modelcontextprotocol/protocolVersion", VERSION,
            "io.modelcontextprotocol/clientCapabilities", Map.of()));
    Map<String, String> headers =
        new LinkedHashMap<>(Map.of("MCP-Protocol-Version", VERSION, "Mcp-Method", method));
    if (params.get("name") instanceof String name) {
      headers.put("Mcp-Name", name);
    }
    return result(post(user, message(method, all), headers));
  }
}
