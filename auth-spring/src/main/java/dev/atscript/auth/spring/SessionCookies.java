package dev.atscript.auth.spring;

import dev.atscript.auth.Tokens;
import dev.atscript.workflow.WorkflowCookie;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.web.util.WebUtils;

/**
 * Reads the tokens of requests, and gives browsers those of a session. For an app that signs its users in
 * with an endpoint of its own:
 *
 * <pre>{@code
 * cookies.set(request, response, sessions.start(user.id()));
 * }</pre>
 */
public final class SessionCookies {
  private static final Set<String> READING = Set.of("GET", "HEAD", "OPTIONS", "TRACE");

  private final AuthProperties set;
  private volatile String refreshPath = "/auth/refresh";

  SessionCookies(AuthProperties set) {
    this.set = set;
  }

  /** @param path of the endpoint for refresh tokens, without the one of the app */
  void refreshPath(String path) {
    refreshPath = path;
  }

  /** The access token of a request, or null. That of a header goes first. */
  String access(HttpServletRequest request) {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (set.bearer()
        && header != null
        && header.length() > 7
        && header.substring(0, 7).toLowerCase(Locale.ROOT).equals("bearer ")) {
      return header.substring(7).strip();
    }
    return fromElsewhere(request) ? null : value(request, set.cookie().name());
  }

  /** The refresh token of a request, or null. */
  String refresh(HttpServletRequest request) {
    return fromElsewhere(request) ? null : value(request, set.cookie().refreshName());
  }

  private static String value(HttpServletRequest request, String name) {
    Cookie cookie = WebUtils.getCookie(request, name);
    return cookie == null || cookie.getValue().isEmpty() ? null : cookie.getValue();
  }

  /**
   * Whether a page of another site has the browser send a request that changes something. Its cookies count
   * for nothing then, whatever {@code SameSite} they have.
   */
  private static boolean fromElsewhere(HttpServletRequest request) {
    return !READING.contains(request.getMethod())
        && "cross-site".equals(request.getHeader("Sec-Fetch-Site"));
  }

  /** Gives the browser the tokens of a session. */
  public void set(HttpServletRequest request, HttpServletResponse response, Tokens tokens) {
    of(request, tokens).forEach(cookie -> add(response, cookie));
  }

  /** The cookies with the tokens of a session. */
  List<WorkflowCookie> of(HttpServletRequest request, Tokens tokens) {
    WorkflowCookie access = of(set.cookie().name(), tokens.access(), "/", kept(tokens.accessExpiresAt()));
    return tokens.refresh() == null
        ? List.of(access)
        : List.of(
            access,
            of(
                set.cookie().refreshName(), tokens.refresh(), refreshPath(request),
                kept(tokens.refreshExpiresAt())));
  }

  private String refreshPath(HttpServletRequest request) {
    return request.getContextPath() + refreshPath;
  }

  private Duration kept(long until) {
    return set.cookie().persistent()
        ? Duration.ofSeconds(Math.max(0, (until - System.currentTimeMillis()) / 1000))
        : null;
  }

  /** Has the browser forget them. */
  public void clear(HttpServletRequest request, HttpServletResponse response) {
    add(response, of(set.cookie().name(), "", "/", Duration.ZERO));
    add(response, of(set.cookie().refreshName(), "", refreshPath(request), Duration.ZERO));
  }

  /** A cookie with the settings of the app. */
  WorkflowCookie of(String name, String value, String path, Duration kept) {
    return new WorkflowCookie(
        name, value, kept, path, true, set.cookie().secure(), set.cookie().sameSite(), set.cookie().domain());
  }

  private static void add(HttpServletResponse response, WorkflowCookie cookie) {
    ResponseCookie.ResponseCookieBuilder out =
        ResponseCookie.from(cookie.name(), cookie.value())
            .path(cookie.path())
            .httpOnly(cookie.httpOnly())
            .secure(cookie.secure())
            .sameSite(cookie.sameSite())
            .domain(cookie.domain());
    if (cookie.maxAge() != null) {
      out.maxAge(cookie.maxAge());
    }
    response.addHeader(HttpHeaders.SET_COOKIE, out.build().toString());
  }
}
