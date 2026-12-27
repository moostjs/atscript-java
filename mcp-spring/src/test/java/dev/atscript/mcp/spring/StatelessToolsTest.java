package dev.atscript.mcp.spring;

import java.util.Map;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/** Clients of the protocol before July 2026, without sessions. */
@SpringBootTest(
    classes = ToolsTest.App.class,
    properties = "spring.ai.mcp.server.protocol=STATELESS",
    webEnvironment = WebEnvironment.RANDOM_PORT)
class StatelessToolsTest extends ToolsTest {
  @Override
  Map<String, Object> send(String user, String method, Map<String, Object> params) throws Exception {
    return result(post(user, message(method, params), Map.of("MCP-Protocol-Version", "2025-06-18")));
  }
}
