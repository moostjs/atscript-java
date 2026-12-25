package dev.atscript.arbac.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Subject;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * A client can send the headers of a request and keep its body back for minutes. The roles that count are
 * those of the moment the body is in.
 */
@SpringBootTest(classes = HeldBodyTest.App.class, webEnvironment = WebEnvironment.RANDOM_PORT)
class HeldBodyTest {
  private static final List<Object> FILTERS = new CopyOnWriteArrayList<>();
  private static volatile List<String> roles;

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    AccessTest.TicketController.class, AccessTest.BoardController.class, AccessTest.TagController.class,
    AccessTest.BookController.class, AccessTest.LevelController.class, ReportController.class,
    ImportController.class
  })
  static class App {
    @Bean
    DataSource tables() {
      return Served.copy();
    }

    @Bean
    Arbac<String> roles() {
      return new Arbac<>(AccessTest.ROLES);
    }

    @Bean
    CurrentSubject<String> user() {
      return () -> roles == null ? null : new Subject<>("u", roles, () -> "someone");
    }
  }

  @RestController
  static class ReportController {
    /** (what comes first is made before the body is read) */
    @PostMapping("/reports")
    @ArbacResource("Ticket")
    @ArbacAction("query")
    void report(Grant grant, @RequestBody Map<String, Object> body) {
      FILTERS.add(grant.filter());
    }
  }

  @RestController
  static class ImportController {
    private final CurrentAccess<String> access;

    ImportController(CurrentAccess<String> access) {
      this.access = access;
    }

    @PostMapping("/import")
    @ArbacResource("Ticket")
    @ArbacAction("query")
    void add(InputStream body) throws Exception {
      byte[] all = body.readAllBytes();
      access.refresh();
      access.require("Ticket", "query");
      FILTERS.add(all.length);
    }
  }

  @LocalServerPort private int port;

  @BeforeEach
  void forget() {
    AccessTest.CALLS.clear();
    FILTERS.clear();
  }

  private String held(String method, String path, String body, List<String> before, List<String> after)
      throws Exception {
    roles = before;
    try (Socket socket = new Socket("127.0.0.1", port)) {
      socket.setSoTimeout(15_000);
      var out = socket.getOutputStream();
      out.write(
          (method + " " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nContent-Type: application/json"
                  + "\r\nContent-Length: " + body.length() + "\r\n\r\n" + body.substring(0, 3))
              .getBytes(StandardCharsets.UTF_8));
      out.flush();
      Thread.sleep(1_300);
      roles = after;
      out.write(body.substring(3).getBytes(StandardCharsets.UTF_8));
      out.flush();
      return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8).split(" ")[1];
    }
  }

  private static final List<String> NONE = List.of("tags");

  @Test
  void aWriteNeedsTheRoleWhenItsBodyIsIn() throws Exception {
    String change = "{\"id\":2,\"title\":\"late\"}";
    assertThat(held("PATCH", "/tickets", change, List.of("writer"), NONE)).isEqualTo("403");
    assertThat(held("PATCH", "/tickets", change, List.of("writer"), null)).isEqualTo("401");
    assertThat(held("PATCH", "/tickets", change, List.of("writer"), List.of("writer"))).isEqualTo("200");
  }

  @Test
  void anActionNeedsTheRoleWhenItsBodyIsIn() throws Exception {
    String two = "{\"ids\":{\"id\":2}}";
    assertThat(held("POST", "/tickets/actions/approve", two, List.of("triage"), NONE)).isEqualTo("403");
    assertThat(AccessTest.CALLS).isEmpty();
    assertThat(held("POST", "/tickets/actions/approve", two, List.of("triage"), List.of("triage"))).isEqualTo("200");
    assertThat(AccessTest.CALLS).containsExactly("approve 2");
  }

  @Test
  void anActionByAQueryNeedsTheRoleWhenItsBodyIsIn() throws Exception {
    String all = "{\"query\":{\"q\":\"\"}}";
    assertThat(held("POST", "/tickets/actions/close", all, List.of("closer", "lead"), List.of("lead"))).isEqualTo("403");
    assertThat(AccessTest.CALLS).isEmpty();
  }

  /** (what comes as a stream is with the endpoint before it is all there) */
  @Test
  void anEndpointThatReadsAStreamCanAskAgain() throws Exception {
    assertThat(held("POST", "/import", "{\"a\":1}", List.of("lead"), List.of("lead"))).isEqualTo("200");
    assertThat(held("POST", "/import", "{\"a\":1}", List.of("lead"), NONE)).isEqualTo("403");
    assertThat(FILTERS).containsExactly(7);
  }

  @Test
  void aGrantIsThatOfTheMomentTheBodyIsIn() throws Exception {
    assertThat(held("POST", "/reports", "{\"a\":1}", List.of("lead"), List.of("reader2"))).isEqualTo("200");
    assertThat(FILTERS).containsExactly(Map.of("agentId", 2));
    assertThat(held("POST", "/reports", "{\"a\":1}", List.of("lead"), NONE)).isEqualTo("403");
  }
}
