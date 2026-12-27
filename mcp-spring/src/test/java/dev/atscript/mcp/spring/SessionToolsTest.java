package dev.atscript.mcp.spring;

import java.util.Map;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;

/** Clients that keep a session, as the protocol before July 2026 has it: what Spring AI serves by default. */
@SpringBootTest(
    classes = ToolsTest.App.class,
    properties = "spring.ai.mcp.server.protocol=STREAMABLE",
    webEnvironment = WebEnvironment.RANDOM_PORT)
class SessionToolsTest extends ToolsTest {
  @Override
  Map<String, Object> send(String user, String method, Map<String, Object> params) throws Exception {
    Map<String, Object> hello =
        Map.of(
            "protocolVersion", "2025-06-18",
            "capabilities", Map.of(),
            "clientInfo", Map.of("name", "test", "version", "1"));
    var opened = post(user, message("initialize", hello), Map.of());
    result(opened);
    String session = opened.headers().firstValue("Mcp-Session-Id").orElseThrow();
    return result(post(user, message(method, params), Map.of("Mcp-Session-Id", session)));
  }
}
