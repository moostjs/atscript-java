package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.Tokens;
import dev.atscript.auth.Users;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** The sessions of an app without a security of its own. */
@SpringBootTest(classes = App.class, properties = "spring.main.banner-mode=off")
@DirtiesContext
class AuthControllerTest {
  private static final String JSON = "application/json";

  @Autowired private WebApplicationContext context;
  @Autowired private Users<App.AppUser> users;
  @Autowired private Sessions sessions;
  private MockMvc web;
  private String ann;

  @BeforeEach
  void start() {
    web =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
            .build();
    ann =
        users
            .findByHandle("ann")
            .orElseGet(() -> users.create("ann", "right", Map.of("email", "ann@example.com")))
            .id();
    users.activate(ann);
    sessions.revokeAll(ann);
  }

  private MockHttpServletResponse ask(MockHttpServletRequestBuilder request, Tokens tokens) throws Exception {
    if (tokens != null) {
      request.cookie(
          new Cookie("aooth_session", tokens.access()), new Cookie("aooth_refresh", tokens.refresh()));
    }
    return web.perform(request).andReturn().getResponse();
  }

  private static MockHttpServletRequestBuilder get(String path) {
    return MockMvcRequestBuilders.get(path);
  }

  private static MockHttpServletRequestBuilder post(String path) {
    return MockMvcRequestBuilders.post(path);
  }

  private static Map<String, Object> body(MockHttpServletResponse response) throws Exception {
    return App.map(AtJson.parse(response.getContentAsString()));
  }

  private static void refused(MockHttpServletResponse response, int status, String code) throws Exception {
    assertThat(response.getStatus()).isEqualTo(status);
    assertThat(body(response)).containsEntry("code", code).containsEntry("statusCode", (long) status);
  }

  @Test
  void onlyWhoIsSignedInGetsIn() throws Exception {
    refused(ask(get("/who"), null), 401, "AOOTH_AUTH_REQUIRED");
    refused(ask(get("/none"), null), 401, "AOOTH_AUTH_REQUIRED");
    refused(ask(get("/api/auth/more"), null), 401, "AOOTH_AUTH_REQUIRED");
    refused(ask(get("/api/auth/sessions"), null), 401, "AOOTH_AUTH_REQUIRED");
    refused(ask(get("/api/auth/status"), null), 401, "AOOTH_NOT_AUTHENTICATED");
    Tokens tokens = sessions.start(ann, new Sessions.Grant().with(Map.of("tenant", "t1")));
    assertThat(AtJson.parse(ask(get("/who"), tokens).getContentAsString()))
        .isEqualTo(List.of(ann, Map.of("tenant", "t1")));
    // (a refresh token opens nothing)
    refused(
        ask(get("/who").cookie(new Cookie("aooth_session", tokens.refresh())), null), 401,
        "AOOTH_CREDENTIAL_INVALID");
    for (String scheme : List.of("Bearer ", "bearer ")) {
      assertThat(ask(get("/who").header("Authorization", scheme + tokens.access()), null).getStatus())
          .isEqualTo(200);
    }
    refused(ask(get("/who").header("Authorization", "Basic " + tokens.access()), null), 401, "AOOTH_AUTH_REQUIRED");
    MockHttpServletRequest request =
        web.perform(get("/who").cookie(new Cookie("aooth_session", tokens.access()))).andReturn().getRequest();
    assertThat(request.getSession(false)).isNull();
    assertThat(ask(get("/none"), tokens).getStatus()).isEqualTo(404);
    Map<String, Object> status = body(ask(get("/api/auth/status"), tokens));
    assertThat(status)
        .containsEntry("userId", ann)
        .containsEntry("kind", "session")
        .containsEntry("method", "token")
        .containsEntry("tenant", "t1")
        .containsKeys("sessionId", "credentialId", "expiresAt");
    assertThat(status.toString()).doesNotContain(tokens.access());
  }

  @Test
  void aPageOfAnotherSiteCannotUseTheCookies() throws Exception {
    Tokens tokens = sessions.start(ann);
    refused(ask(post("/change").header("Sec-Fetch-Site", "cross-site"), tokens), 401, "AOOTH_AUTH_REQUIRED");
    refused(
        ask(post("/api/auth/refresh").header("Sec-Fetch-Site", "cross-site"), tokens), 401,
        "MISSING_REFRESH_TOKEN");
    for (String from : List.of("same-origin", "same-site", "none")) {
      assertThat(ask(post("/change").header("Sec-Fetch-Site", from), tokens).getStatus()).isEqualTo(200);
    }
    // (a link from elsewhere, and a program with its token)
    assertThat(ask(get("/who").header("Sec-Fetch-Site", "cross-site"), tokens).getStatus()).isEqualTo(200);
    assertThat(
            ask(
                    post("/change")
                        .header("Sec-Fetch-Site", "cross-site")
                        .header("Authorization", "Bearer " + tokens.access()),
                    null)
                .getStatus())
        .isEqualTo(200);
  }

  @Test
  void refreshes() throws Exception {
    Tokens tokens = sessions.start(ann);
    MockHttpServletResponse response = ask(post("/api/auth/refresh"), tokens);
    assertThat(response.getStatus()).isEqualTo(200);
    assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(body(response)).containsOnlyKeys("userId", "accessExpiresAt", "refreshExpiresAt");
    List<String> cookies = response.getHeaders("Set-Cookie");
    assertThat(cookies).hasSize(2);
    assertThat(cookies.get(0))
        .startsWith("aooth_session=")
        .contains("Path=/;", "Secure", "HttpOnly", "SameSite=Lax")
        .doesNotContain("Max-Age");
    assertThat(cookies.get(1)).startsWith("aooth_refresh=").contains("Path=/api/auth/refresh;");
    Tokens next =
        new Tokens(
            ann, response.getCookie("aooth_session").getValue(), 0,
            response.getCookie("aooth_refresh").getValue(), 0);
    assertThat(ask(get("/who"), next).getStatus()).isEqualTo(200);
    // a program
    MockHttpServletResponse program =
        ask(
            post("/api/auth/refresh")
                .contentType(JSON)
                .content(AtJson.write(Map.of("refreshToken", next.refresh()))),
            null);
    assertThat(body(program)).containsKeys("accessToken", "refreshToken");
    assertThat(program.getHeaders("Set-Cookie")).isEmpty();
    refused(ask(post("/api/auth/refresh"), null), 401, "MISSING_REFRESH_TOKEN");
    MockHttpServletResponse wrong =
        ask(post("/api/auth/refresh").cookie(new Cookie("aooth_refresh", "x")), null);
    refused(wrong, 401, "INVALID_REFRESH_TOKEN");
    assertThat(wrong.getHeaders("Set-Cookie")).hasSize(2).allMatch(one -> one.contains("Max-Age=0"));
    users.deactivate(ann);
    refused(ask(post("/api/auth/refresh"), sessions.start(ann)), 401, "INVALID_REFRESH_TOKEN");
  }

  @Test
  void signsOut() throws Exception {
    Tokens tokens = sessions.start(ann);
    Tokens other = sessions.start(ann);
    MockHttpServletResponse response = ask(post("/api/auth/logout"), tokens);
    assertThat(body(response)).isEqualTo(Map.of("ok", true));
    assertThat(response.getHeaders("Set-Cookie")).hasSize(2).allMatch(one -> one.contains("Max-Age=0"));
    refused(ask(get("/who"), tokens), 401, "AOOTH_CREDENTIAL_INVALID");
    refused(ask(post("/api/auth/refresh"), tokens), 401, "INVALID_REFRESH_TOKEN");
    MockHttpServletResponse late =
        ask(post("/api/auth/logout").cookie(new Cookie("aooth_session", tokens.access())), null);
    refused(late, 401, "AOOTH_NOT_AUTHENTICATED");
    // (the browser may still have a token to refresh the session with)
    assertThat(late.getHeaders("Set-Cookie")).hasSize(2).allMatch(one -> one.contains("Max-Age=0"));
    assertThat(ask(get("/who"), other).getStatus()).isEqualTo(200);
  }

  @Test
  void aRefreshTokenAloneEndsItsSession() throws Exception {
    // (also one that was used before)
    Tokens first = sessions.start(ann);
    Tokens next = sessions.refresh(first.refresh());
    sessions.revoke(first.access());
    MockHttpServletResponse program =
        ask(
            post("/api/auth/logout")
                .contentType(JSON)
                .content(AtJson.write(Map.of("refreshToken", first.refresh()))),
            null);
    assertThat(body(program)).isEqualTo(Map.of("ok", true));
    assertThat(sessions.look(next.access())).isEmpty();
    refused(ask(post("/api/auth/refresh"), next), 401, "INVALID_REFRESH_TOKEN");
    // (it says nothing of the browser that sends it)
    assertThat(program.getHeaders("Set-Cookie")).isEmpty();
    // a browser, by its cookie
    Tokens browser = sessions.start(ann);
    MockHttpServletResponse response =
        ask(post("/api/auth/logout").cookie(new Cookie("aooth_refresh", browser.refresh())), null);
    assertThat(body(response)).isEqualTo(Map.of("ok", true));
    assertThat(response.getHeaders("Set-Cookie")).hasSize(2);
    assertThat(sessions.look(browser.access())).isEmpty();
    // (but not for a page of another site)
    Tokens kept = sessions.start(ann);
    refused(
        ask(
            post("/api/auth/logout")
                .header("Sec-Fetch-Site", "cross-site")
                .cookie(new Cookie("aooth_refresh", kept.refresh())),
            null),
        401,
        "AOOTH_NOT_AUTHENTICATED");
    assertThat(sessions.look(kept.access())).isPresent();
    // (the button of a plain page sends a form, and a token may be no text)
    assertThat(
            ask(post("/api/auth/logout").contentType("application/x-www-form-urlencoded"), kept).getStatus())
        .isEqualTo(200);
    refused(
        ask(post("/api/auth/logout").contentType(JSON).content("{\"refreshToken\":{\"$ne\":\"\"}}"), null),
        401,
        "AOOTH_NOT_AUTHENTICATED");
  }

  @Test
  void listsAndEndsSessions() throws Exception {
    Tokens here = sessions.start(ann, new Sessions.Grant().about("ip", "10.0.0.1").about("userAgent", null));
    Tokens there = sessions.start(ann);
    Tokens last = sessions.start(ann);
    sessions.start(ann, new Sessions.Grant().kind("pat").noRefresh());
    List<?> list = (List<?>) AtJson.parse(ask(get("/api/auth/sessions"), here).getContentAsString());
    assertThat(list).hasSize(3);
    Map<String, Object> own =
        App.map(list.stream().filter(one -> App.map(one).get("current").equals(true)).findFirst().orElseThrow());
    assertThat(own).containsEntry("metadata", Map.of("ip", "10.0.0.1")).doesNotContainKey("kind");
    assertThat((List<?>) AtJson.parse(ask(get("/api/auth/sessions?kind=pat, session"), here).getContentAsString()))
        .hasSize(4);
    String id = sessions.look(there.access()).orElseThrow().sessionId();
    assertThat(ask(MockMvcRequestBuilders.delete("/api/auth/sessions/" + id), here).getStatus()).isEqualTo(200);
    assertThat(sessions.look(there.access())).isEmpty();
    refused(ask(MockMvcRequestBuilders.delete("/api/auth/sessions"), here), 400, "LOGOUT_OTHERS_REQUIRED");
    // (the token of a script goes as well)
    assertThat(body(ask(MockMvcRequestBuilders.delete("/api/auth/sessions?others=true"), here)))
        .isEqualTo(Map.of("revoked", 2L));
    assertThat(sessions.look(last.access())).isEmpty();
    assertThat(sessions.look(here.access())).isPresent();
    // (nobody ends the session of someone else)
    Tokens bob = sessions.start("bob");
    String his = sessions.look(bob.access()).orElseThrow().sessionId();
    ask(MockMvcRequestBuilders.delete("/api/auth/sessions/" + his), here);
    assertThat(sessions.look(bob.access())).isPresent();
  }
}
