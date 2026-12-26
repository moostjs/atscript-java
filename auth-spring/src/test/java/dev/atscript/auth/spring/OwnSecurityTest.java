package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.Translator;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.UserException;
import dev.atscript.auth.Users;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.spring.AtReadOnlyTableController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.net.CookieManager;
import java.net.HttpCookie;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** An app that has its own security, and its own endpoint to sign in, over HTTP. */
@SpringBootTest(
    classes = OwnSecurityTest.OwnApp.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.main.banner-mode=off", "atscript.auth.cookie.secure=false", "atscript.auth.cookie.persistent=true",
      "atscript.auth.cookie.name=mine", "atscript.auth.bearer=false"
    })
@DirtiesContext
class OwnSecurityTest {
  @Import({App.class, OwnSecurityTest.People.class})
  static class OwnApp {
    @Bean
    SecurityFilterChain security(HttpSecurity http) {
      return http.with(new AtscriptSignIn(), signIn -> {})
          .authorizeHttpRequests(
              all ->
                  all.requestMatchers("/login", "/who", "/api/auth/**")
                      .permitAll()
                      .requestMatchers(HttpMethod.GET, "/people/**")
                      .hasRole("ADMIN")
                      .requestMatchers("/admin")
                      .hasRole("ADMIN")
                      .anyRequest()
                      .authenticated())
          .build();
    }

    @Bean
    SessionAuthorities authorities() {
      return session ->
          "t-admin".equals(session.data().get("tenant"))
              ? List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))
              : List.of();
    }

    @Bean
    Translator translator() {
      return Translator.of("en", Map.of("de", Map.of("AOOTH_AUTH_REQUIRED", "Bitte anmelden", "FORBIDDEN", "Verboten")));
    }

    @Bean
    Login login(Users<App.AppUser> users, Sessions sessions, SessionCookies cookies) {
      return new Login(users, sessions, cookies);
    }
  }

  /** A table that only some may read, by a rule for the GET of its paths. */
  @RestController
  @RequestMapping("/people")
  static class People extends AtReadOnlyTableController<App.AppUser> {
    People(Database database) {
      super(App.AppUser.TYPE, database);
    }
  }

  @RestController
  static class Login {
    private final Users<App.AppUser> users;
    private final Sessions sessions;
    private final SessionCookies cookies;

    Login(Users<App.AppUser> users, Sessions sessions, SessionCookies cookies) {
      this.users = users;
      this.sessions = sessions;
      this.cookies = cookies;
    }

    @PostMapping("/login")
    void login(@RequestBody Map<String, String> body, HttpServletRequest request, HttpServletResponse response) {
      try {
        String id = users.login(body.get("name"), body.get("password")).user().id();
        cookies.set(
            request, response,
            sessions.start(id, new Sessions.Grant().with(Map.of("tenant", body.get("tenant")))));
      } catch (UserException e) {
        throw RequestException.unauthorized("Invalid credentials", "INVALID_CREDENTIALS");
      }
    }

    @GetMapping("/admin")
    String admin(@AuthenticationPrincipal Session session) {
      return session.userId();
    }

    @PostMapping("/password")
    void password(@AuthenticationPrincipal Session session, @RequestBody Map<String, String> body) {
      try {
        users.changePassword(session.userId(), body.get("current"), body.get("next"));
      } catch (UserException e) {
        throw e.answer();
      }
    }
  }

  @LocalServerPort private int port;
  @Autowired private Users<App.AppUser> users;
  private final HttpClient browser = HttpClient.newBuilder().cookieHandler(new CookieManager()).build();

  private HttpResponse<String> ask(String method, String path, Object body) throws Exception {
    return browser.send(
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .header("Accept-Language", "de")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(AtJson.write(body)))
            .build(),
        HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void signsInWithAnEndpointOfItsOwn() throws Exception {
    String id = users.create("ann", "right", Map.of()).id();
    users.activate(id);
    HttpResponse<String> nobody = ask("GET", "/admin", null);
    assertThat(nobody.statusCode()).isEqualTo(401);
    assertThat(nobody.body()).contains("Bitte anmelden", "AOOTH_AUTH_REQUIRED");
    assertThat(ask("GET", "/who", null).body()).isEqualTo("null");
    assertThat(ask("POST", "/login", Map.of("name", "ann", "password", "wrong", "tenant", "t")).statusCode())
        .isEqualTo(401);
    HttpResponse<String> in = ask("POST", "/login", Map.of("name", "ann", "password", "right", "tenant", "t"));
    assertThat(in.statusCode()).isEqualTo(200);
    assertThat(in.headers().allValues("Set-Cookie"))
        .hasSize(2)
        .allMatch(one -> one.contains("Max-Age=") && !one.contains("Secure") && !one.contains("Max-Age=0"))
        .anyMatch(one -> one.startsWith("mine="));
    HttpResponse<String> refused = ask("GET", "/admin", null);
    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(refused.body()).contains("Verboten");
    // (what is read by POST is asked for by a GET inside of the app: a rule for that counts)
    HttpResponse<String> byPost = ask("POST", "/people/query", Map.of("q", "$select=username"));
    assertThat(byPost.statusCode()).isEqualTo(403);
    assertThat(byPost.body()).contains("Verboten").doesNotContain("ann");
    HttpResponse<String> wrong = ask("POST", "/password", Map.of("current", "wrong", "next", "x"));
    assertThat(wrong.statusCode()).isEqualTo(400);
    assertThat(wrong.body()).contains("INVALID_CREDENTIALS", "currentPassword");
    assertThat(ask("POST", "/api/auth/refresh", null).statusCode()).isEqualTo(200);
    HttpResponse<String> again = ask("POST", "/login", Map.of("name", "ann", "password", "right", "tenant", "t-admin"));
    assertThat(again.statusCode()).as(again.body()).isEqualTo(200);
    // (nobody is kept in an HTTP session: whoever signs in next would go on as the one before)
    assertThat(ask("GET", "/who", null).body()).contains("t-admin");
    assertThat(((CookieManager) browser.cookieHandler().orElseThrow()).getCookieStore().getCookies())
        .extracting(HttpCookie::getName)
        .containsExactlyInAnyOrder("mine", "aooth_refresh");
    assertThat(ask("GET", "/admin", null).body()).isEqualTo(id);
    assertThat(ask("POST", "/people/query", Map.of("q", "$select=username")).body())
        .contains("\"username\":\"ann\"");
    assertThat(ask("GET", "/nothing", null).statusCode()).isEqualTo(404);
    ask("POST", "/api/auth/logout", null);
    assertThat(ask("GET", "/admin", null).statusCode()).isEqualTo(401);
  }
}
