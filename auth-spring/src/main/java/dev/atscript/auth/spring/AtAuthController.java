package dev.atscript.auth.spring;

import dev.atscript.AtJson;
import dev.atscript.auth.Session;
import dev.atscript.auth.SessionInfo;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TokenException;
import dev.atscript.auth.Tokens;
import dev.atscript.auth.User;
import dev.atscript.auth.Users;
import dev.atscript.db.RequestException;
import dev.atscript.workflow.spring.WorkflowEndpoint;
import dev.atscript.workflow.spring.WorkflowSupport;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The sessions of users for their browsers, as {@code @aooth/auth-moost} has them:
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/auth")
 * class AuthController extends AtAuthController {}
 * }</pre>
 *
 * <table>
 * <caption>The endpoints</caption>
 * <tr><td>{@code GET status}</td><td>who is signed in, or 401</td></tr>
 * <tr><td>{@code POST refresh}</td><td>new tokens for the refresh token</td></tr>
 * <tr><td>{@code POST logout}</td><td>ends the session, also with nothing but a refresh token</td></tr>
 * <tr><td>{@code GET sessions}</td><td>where the user is signed in</td></tr>
 * <tr><td>{@code DELETE sessions/{id}}</td><td>ends one of these sessions</td></tr>
 * <tr><td>{@code DELETE sessions?others=true}</td><td>ends all but the current one</td></tr>
 * <tr><td>{@code POST trigger}</td><td>the workflows of who is not signed in: {@code auth/login/flow},
 *     {@code auth/recovery/flow}, {@code auth/signup/flow} and {@code auth/invite/start}</td></tr>
 * <tr><td>{@code POST change-password}</td><td>{@code auth/change-password/flow}</td></tr>
 * <tr><td>{@code POST add-mfa}</td><td>{@code auth/add-mfa/flow}: second factors</td></tr>
 * <tr><td>{@code GET invite/post-redemption?uid=}</td><td>what to tell someone whose invitation was
 *     used</td></tr>
 * </table>
 *
 * <p>The last four need a bean that extends {@link AtSignIn}.
 */
public abstract class AtAuthController implements SmartInitializingSingleton {
  private Sessions sessions;
  private Users<?> users;
  private SessionCookies cookies;
  private ObjectProvider<AtSignIn<?>> signIn;
  private WorkflowSupport workflows;

  // (null for an app that signs its users in another way)
  private WorkflowEndpoint login;
  private WorkflowEndpoint passwords;
  private WorkflowEndpoint factors;

  @Autowired
  void support(
      Sessions sessions,
      Users<?> users,
      SessionCookies cookies,
      ObjectProvider<AtSignIn<?>> signIn,
      WorkflowSupport workflows) {
    this.sessions = sessions;
    this.users = users;
    this.cookies = cookies;
    this.signIn = signIn;
    this.workflows = workflows;
  }

  @Override
  public final void afterSingletonsInstantiated() {
    if (signIn.getIfAvailable() != null) {
      workflows.once();
      login =
          endpoint(AtSignIn.LOGIN, AtSignIn.RECOVERY, AtSignIn.SIGN_UP, AtSignIn.INVITATION);
      passwords = endpoint(AtSignIn.CHANGE_PASSWORD);
      factors = endpoint(AtSignIn.FACTORS);
    }
  }

  private WorkflowEndpoint endpoint(String... flows) {
    return workflows.endpoint(
        // (what forms are told is made anew each time, in the language of the request)
        trigger ->
            trigger
                .outlet(signIn.getObject().accounts().links())
                // (what was tried is counted elsewhere: nobody gets more tries by it)
                .restoreAfter(AtAuthController::mayTryAgain, 5)
                .beforeKeep((state, pause) -> ((Map<?, ?>) state.context()).remove("public")),
        flows);
  }

  private static boolean mayTryAgain(Throwable e) {
    return !(e instanceof RequestException refused) || refused.status() == 429 || refused.status() >= 500;
  }

  private static ResponseEntity<byte[]> run(
      WorkflowEndpoint endpoint, HttpServletRequest request, byte[] body) {
    if (endpoint == null) {
      throw RequestException.notFound();
    }
    return endpoint.answer(request, body);
  }

  // (JSON only: a form of another site can send anything else)

  @AuthPaths.Open
  @PostMapping(path = "trigger", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> trigger(HttpServletRequest request, @RequestBody byte[] body) {
    return run(login, request, body);
  }

  @PostMapping(path = "change-password", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> changePassword(HttpServletRequest request, @RequestBody byte[] body) {
    return run(passwords, request, body);
  }

  @PostMapping(path = "add-mfa", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<byte[]> addMfa(HttpServletRequest request, @RequestBody byte[] body) {
    return run(factors, request, body);
  }

  @AuthPaths.Open
  @GetMapping("invite/post-redemption")
  ResponseEntity<byte[]> invited(@RequestParam(name = "uid", required = false) String uid) {
    AtSignIn<?> known = signIn.getIfAvailable();
    if (known == null) {
      throw RequestException.notFound();
    }
    return json(known.accounts().afterwards(uid));
  }

  static Session current() {
    Authentication there = SecurityContextHolder.getContext().getAuthentication();
    return there instanceof SessionAuthentication one ? one.getPrincipal() : null;
  }

  static Session signedIn() {
    Session out = current();
    if (out == null) {
      throw RequestException.unauthorized("Not authenticated", "AOOTH_NOT_AUTHENTICATED");
    }
    return out;
  }

  private static ResponseEntity<byte[]> json(Object value) {
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_JSON)
        .cacheControl(CacheControl.noStore())
        .body(AtJson.write(value).getBytes(StandardCharsets.UTF_8));
  }

  /**
   * More about a session for the list, as where its {@code ip} is or a name for its device.
   *
   * @param told {@code sessionId}, {@code createdAt}, {@code expiresAt}, {@code metadata}, …
   */
  protected void describe(SessionInfo session, Map<String, Object> told) {}

  @AuthPaths.Open
  @GetMapping("status")
  ResponseEntity<byte[]> status() {
    Session session = signedIn();
    Map<String, Object> out = new LinkedHashMap<>(session.data());
    out.put("userId", session.userId());
    out.put("method", "token");
    out.put("kind", session.kind());
    out.put("credentialId", session.tokenId());
    out.put("sessionId", session.sessionId());
    out.put("expiresAt", session.expiresAt());
    return json(out);
  }

  /** (a program sends its token in the body, and gets the new ones there) */
  @AuthPaths.Open
  @PostMapping("refresh")
  ResponseEntity<byte[]> refresh(
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestBody(required = false) Map<String, Object> body) {
    String sent = sent(body);
    String token = sent == null ? cookies.refresh(request) : sent;
    if (token == null) {
      throw RequestException.unauthorized("Missing refresh token", "MISSING_REFRESH_TOKEN");
    }
    Tokens next;
    try {
      next =
          sessions.refresh(
              token,
              one -> {
                // (a token of an OAuth client is for that client; it goes on elsewhere)
                if (one.metadata().containsKey("authzClientId")
                    || !users.find(one.userId()).map(User::active).orElse(false)) {
                  throw RequestException.unauthorized("Invalid refresh token", "INVALID_REFRESH_TOKEN");
                }
              });
    } catch (TokenException | RequestException e) {
      if (sent == null) {
        cookies.clear(request, response);
      }
      throw RequestException.unauthorized("Invalid refresh token", "INVALID_REFRESH_TOKEN");
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("userId", next.userId());
    out.put("accessExpiresAt", next.accessExpiresAt());
    out.put("refreshExpiresAt", next.refreshExpiresAt());
    if (sent == null) {
      cookies.set(request, response, next);
    } else {
      out.put("accessToken", next.access());
      out.put("refreshToken", next.refresh());
    }
    return json(out);
  }

  private static String sent(Map<String, Object> body) {
    return body != null && body.get("refreshToken") instanceof String token ? token : null;
  }

  @AuthPaths.Open
  @PostMapping("logout")
  ResponseEntity<byte[]> logout(
      HttpServletRequest request,
      HttpServletResponse response,
      @RequestBody(required = false) byte[] body) {
    Session session = current();
    String sent = sent(object(body));
    // (also when the access token is over: the browser may still have one to refresh it with)
    // (but not for a page of another site that sends the browser here)
    if (!SessionCookies.fromElsewhere(request) && (session != null || sent == null)) {
      cookies.clear(request, response);
    }
    String token = sent == null ? cookies.refresh(request) : sent;
    if (token == null) {
      session = signedIn();
    }
    if (session != null) {
      sessions.endSession(session.userId(), session.sessionId());
    }
    if (token != null) {
      sessions.endSessionOf(token);
    }
    return json(Map.of("ok", true));
  }

  /** What was sent, or null for anything but a JSON object: a button of a plain page sends a form. */
  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(byte[] body) {
    try {
      return body != null && AtJson.parse(new String(body, StandardCharsets.UTF_8)) instanceof Map<?, ?> out
          ? (Map<String, Object>) out
          : null;
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  /** @param kind the kinds of sessions, separated by commas; those of people by default */
  @GetMapping("sessions")
  ResponseEntity<byte[]> sessions(@RequestParam(name = "kind", required = false) String kind) {
    Session current = signedIn();
    String[] kinds =
        kind == null
            ? new String[0]
            : Arrays.stream(kind.split(",")).map(String::strip).filter(one -> !one.isEmpty()).toArray(String[]::new);
    List<Object> out =
        sessions.of(current.userId(), kinds).stream()
            .<Object>map(one -> told(one, one.sessionId().equals(current.sessionId())))
            .toList();
    return json(out);
  }

  private Map<String, Object> told(SessionInfo one, boolean current) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("sessionId", one.sessionId());
    out.put("userId", one.userId());
    out.put("createdAt", one.createdAt());
    out.put("expiresAt", one.expiresAt());
    if (one.lastSeenAt() != 0) {
      out.put("lastSeenAt", one.lastSeenAt());
    }
    if (!one.metadata().isEmpty()) {
      out.put("metadata", one.metadata());
    }
    if (!one.kind().equals(Sessions.SESSION)) {
      out.put("kind", one.kind());
    }
    describe(one, out);
    out.put("current", current);
    return out;
  }

  @DeleteMapping("sessions/{sessionId}")
  ResponseEntity<byte[]> end(@PathVariable("sessionId") String sessionId) {
    sessions.endSession(signedIn().userId(), sessionId);
    return json(Map.of("ok", true));
  }

  @DeleteMapping("sessions")
  ResponseEntity<byte[]> endOthers(@RequestParam(name = "others", required = false) String others) {
    if (!"true".equals(others)) {
      throw RequestException.refused(
          400, "Bad Request", "Pass ?others=true to log out other sessions", "LOGOUT_OTHERS_REQUIRED",
          Map.of());
    }
    Session session = signedIn();
    return json(Map.of("revoked", sessions.endOthers(session.userId(), session.sessionId())));
  }
}
