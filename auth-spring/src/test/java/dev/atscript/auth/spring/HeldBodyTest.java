package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.Users;
import jakarta.servlet.http.HttpServletRequest;
import java.io.InputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * A client can send the headers of a request and keep its body back for minutes. The session that counts is
 * the one there is when the body is in.
 */
@SpringBootTest(
    classes = HeldBodyTest.OwnApp.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.main.banner-mode=off")
class HeldBodyTest {
  private static final List<String> WRITTEN = new CopyOnWriteArrayList<>();
  private static volatile boolean admin;

  @Import({App.class, Notes.class, OwnSecurityTest.People.class})
  static class OwnApp {
    @Bean
    SecurityFilterChain security(HttpSecurity http) {
      return http.with(new AtscriptSignIn(), signIn -> {})
          .authorizeHttpRequests(
              all ->
                  all.requestMatchers("/api/auth/**").permitAll()
                      .requestMatchers("/admin").hasRole("ADMIN")
                      .anyRequest().authenticated())
          .build();
    }

    @Bean
    SessionAuthorities authorities() {
      return session -> admin ? List.of(new SimpleGrantedAuthority("ROLE_ADMIN")) : List.of();
    }
  }

  @RestController
  static class Notes {
    @PostMapping("/object")
    void object(@AuthenticationPrincipal Session session, @RequestBody Map<String, Object> body) {
      WRITTEN.add(session.userId() + body);
    }

    @PostMapping("/bytes")
    void bytes(@AuthenticationPrincipal Session session, HttpEntity<byte[]> body) {
      WRITTEN.add(session.userId() + new String(body.getBody(), StandardCharsets.UTF_8));
    }

    @PostMapping("/form")
    void form(@AuthenticationPrincipal Session session, @RequestParam("total") String total) {
      WRITTEN.add(session.userId() + total);
    }

    @PostMapping("/both")
    void both(HttpServletRequest request, @AuthenticationPrincipal Session session, Sum sum) {
      WRITTEN.add(session.userId() + sum.total);
    }

    static class Sum {
      private String total;

      public void setTotal(String total) {
        this.total = total;
      }
    }

    @PostMapping("/file")
    void file(@AuthenticationPrincipal Session session, @RequestParam("total") MultipartFile total) throws Exception {
      WRITTEN.add(session.userId() + new String(total.getBytes(), StandardCharsets.UTF_8));
    }

    @PostMapping("/stream")
    void stream(@AuthenticationPrincipal Session session, InputStream body) throws Exception {
      WRITTEN.add(session.userId() + new String(body.readAllBytes(), StandardCharsets.UTF_8));
    }

    @PostMapping("/raw")
    void raw(HttpServletRequest request) throws Exception {
      WRITTEN.add(new String(request.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    }

    @PostMapping("/admin")
    void admin(@RequestBody Map<String, Object> body) {
      WRITTEN.add("admin" + body);
    }
  }

  @LocalServerPort private int port;
  @Autowired private Sessions sessions;
  @Autowired private Users<App.AppUser> users;
  private String token;

  @BeforeEach
  void signIn() {
    WRITTEN.clear();
    admin = true;
    token = sessions.start("ann").access();
  }

  /** The status of a request whose body comes after {@code meanwhile}. */
  private int held(String path, String type, boolean chunked, String body, Runnable meanwhile) throws Exception {
    byte[] all = body.getBytes(StandardCharsets.UTF_8);
    try (Socket socket = new Socket("127.0.0.1", port)) {
      socket.setSoTimeout(15_000);
      var out = socket.getOutputStream();
      String head =
          "POST " + path + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\nAuthorization: Bearer " + token
              + "\r\nContent-Type: " + type + "\r\n"
              + (chunked ? "Transfer-Encoding: chunked" : "Content-Length: " + all.length) + "\r\n\r\n";
      out.write(head.getBytes(StandardCharsets.UTF_8));
      out.write(part(all, 0, 5, chunked));
      out.flush();
      Thread.sleep(1_300);
      meanwhile.run();
      out.write(part(all, 5, all.length, chunked));
      if (chunked) {
        out.write("0\r\n\r\n".getBytes(StandardCharsets.UTF_8));
      }
      out.flush();
      String answer = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      return Integer.parseInt(answer.split(" ")[1]);
    }
  }

  private static byte[] part(byte[] all, int from, int to, boolean chunked) {
    String text = new String(all, from, to - from, StandardCharsets.UTF_8);
    return (chunked ? Integer.toHexString(to - from) + "\r\n" + text + "\r\n" : text).getBytes(StandardCharsets.UTF_8);
  }

  private static final String FILE =
      "--b\r\ncontent-disposition: form-data; name=\"total\"; filename=\"a.txt\"\r\n\r\n1\r\n--b--\r\n";

  static Stream<Arguments> bodies() {
    return Stream.of(true, false)
        .flatMap(
            chunked ->
                Stream.of(
                    Arguments.of("/object", "application/json", chunked, "{\"total\":\"1\"}", "ann{total=1}"),
                    Arguments.of("/bytes", "application/json", chunked, "{\"total\":\"1\"}", "ann{\"total\":\"1\"}"),
                    Arguments.of("/form", "application/x-www-form-urlencoded", chunked, "total=1", "ann1"),
                    Arguments.of("/both", "application/x-www-form-urlencoded", chunked, "total=1", "ann1"),
                    Arguments.of("/file", "multipart/form-data; boundary=b", chunked, FILE, "ann1")));
  }

  @ParameterizedTest
  @MethodSource("bodies")
  void whoIsStillSignedInGoesThrough(String path, String type, boolean chunked, String body, String written)
      throws Exception {
    assertThat(held(path, type, chunked, body, () -> {})).isEqualTo(200);
    assertThat(WRITTEN).containsExactly(written);
  }

  @ParameterizedTest
  @MethodSource("bodies")
  void whoseSessionHasEndedIsRefused(String path, String type, boolean chunked, String body, String written)
      throws Exception {
    assertThat(held(path, type, chunked, body, () -> sessions.endSessionOf(token))).isEqualTo(401);
    assertThat(WRITTEN).isEmpty();
  }

  @Test
  void whoHasLostARightIsRefused() throws Exception {
    assertThat(held("/admin", "application/json", true, "{\"a\":1}", () -> {})).isEqualTo(200);
    assertThat(held("/admin", "application/json", true, "{\"a\":2}", () -> admin = false)).isEqualTo(403);
    assertThat(WRITTEN).containsExactly("admin{a=1}");
  }

  @Test
  void whoReadsByPostIsAskedAgain() throws Exception {
    String query = "{\"q\":\"$count\"}";
    for (boolean chunked : new boolean[] {true, false}) {
      signIn();
      assertThat(held("/people/query", "application/json", chunked, query, () -> {})).isEqualTo(200);
      assertThat(
              held("/people/query", "application/json", chunked, query, () -> sessions.endSessionOf(token)))
          .isEqualTo(401);
    }
  }

  @Test
  void aStreamIsReadAsItArrives() throws Exception {
    assertThat(held("/stream", "text/plain", true, "hello world", () -> {})).isEqualTo(200);
    assertThat(WRITTEN).containsExactly("annhello world");
  }

  /** (a proxy, for example: the fields are not taken out of what it passes on) */
  @Test
  void whoReadsTheBodyThemselvesGetsAllOfIt() throws Exception {
    assertThat(held("/raw", "application/x-www-form-urlencoded", true, "total=1&b=2", () -> {})).isEqualTo(200);
    assertThat(WRITTEN).containsExactly("total=1&b=2");
  }

  /** (what is open to everybody stays so) */
  @Test
  void whatIsOpenNeedsNoSession() throws Exception {
    String bob = users.create("bob", "right", Map.of()).id();
    users.activate(bob);
    String other = "{\"refreshToken\":\"" + sessions.start(bob).refresh() + "\"}";
    assertThat(held("/api/auth/refresh", "application/json", false, other, () -> sessions.endSessionOf(token)))
        .isEqualTo(200);
  }
}
