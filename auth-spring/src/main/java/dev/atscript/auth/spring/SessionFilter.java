package dev.atscript.auth.spring;

import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Finds out whose session a request belongs to. One with a token that is no longer good goes on as nobody. */
final class SessionFilter extends OncePerRequestFilter {
  /** Tells that there was a token, for the answer to who is not let in. */
  static final String REFUSED = SessionFilter.class.getName() + ".refused";

  private static final String FOUND = SessionFilter.class.getName() + ".found";

  private final Sessions sessions;
  private final SessionCookies cookies;
  private final SessionAuthorities authorities;

  SessionFilter(Sessions sessions, SessionCookies cookies, SessionAuthorities authorities) {
    this.sessions = sessions;
    this.cookies = cookies;
    this.authorities = authorities;
  }

  /** (the page for an error is asked for by the same user, and so is what comes later) */
  @Override
  protected boolean shouldNotFilterErrorDispatch() {
    return false;
  }

  @Override
  protected boolean shouldNotFilterAsyncDispatch() {
    return false;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication there = SecurityContextHolder.getContext().getAuthentication();
    String token = cookies.access(request);
    // (someone the app has signed in in another way stays)
    if (token != null
        && (there == null
            || there instanceof AnonymousAuthenticationToken
            || there instanceof SessionAuthentication)) {
      SessionAuthentication found = (SessionAuthentication) request.getAttribute(FOUND);
      if (found == null) {
        Session session = sessions.look(token).orElse(null);
        found = session == null ? null : new SessionAuthentication(session, authorities.of(session));
      }
      if (found == null) {
        refuse(request);
      } else {
        accept(request, found);
      }
    }
    chain.doFilter(request, response);
  }

  /** The request goes on as nobody's. */
  static void refuse(HttpServletRequest request) {
    request.removeAttribute(FOUND);
    request.setAttribute(REFUSED, true);
    SecurityContextHolder.clearContext();
  }

  static void accept(HttpServletRequest request, SessionAuthentication found) {
    request.setAttribute(FOUND, found);
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(found);
    SecurityContextHolder.setContext(context);
  }
}
