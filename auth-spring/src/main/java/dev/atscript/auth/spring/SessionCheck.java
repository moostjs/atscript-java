package dev.atscript.auth.spring;

import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.db.RequestException;
import dev.atscript.spring.LateBodyCheck;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

/** Looks up the session of a request again, when its body was long in coming. */
final class SessionCheck implements LateBodyCheck {
  private final Sessions sessions;
  private final SessionCookies cookies;
  private final SessionAuthorities authorities;
  private final AuthPaths paths;

  SessionCheck(
      Sessions sessions, SessionCookies cookies, ObjectProvider<SessionAuthorities> authorities, AuthPaths paths) {
    this.sessions = sessions;
    this.cookies = cookies;
    this.authorities = authorities.getIfAvailable(() -> one -> List.of());
    this.paths = paths;
  }

  @Override
  public void checkAgain(HttpServletRequest request, HandlerMethod method) {
    Authentication there = SecurityContextHolder.getContext().getAuthentication();
    if (!(there instanceof SessionAuthentication)) {
      return;
    }
    String token = cookies.access(request);
    Session session = token == null ? null : sessions.look(token).orElse(null);
    if (session == null) {
      SessionFilter.refuse(request);
      if (paths.open(request)) {
        return;
      }
      throw AtscriptSignIn.unauthorized(request);
    }
    SessionAuthentication now = new SessionAuthentication(session, authorities.of(session));
    if (!now.getAuthorities().containsAll(there.getAuthorities())) {
      // (one of them may be why the app let the request in)
      throw RequestException.forbidden("Forbidden", "FORBIDDEN", null);
    }
    SessionFilter.accept(request, now);
  }
}
