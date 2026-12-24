package dev.atscript.auth.spring;

import dev.atscript.auth.Session;
import java.util.Collection;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;

/**
 * A signed-in user for Spring Security. Its name is the id of the user, its principal the {@link Session}:
 * {@code @AuthenticationPrincipal Session session}.
 */
public final class SessionAuthentication extends AbstractAuthenticationToken {
  private final transient Session session;

  SessionAuthentication(Session session, Collection<? extends GrantedAuthority> authorities) {
    super(authorities);
    this.session = session;
    setAuthenticated(true);
  }

  @Override
  public String getName() {
    return session.userId();
  }

  @Override
  public Session getPrincipal() {
    return session;
  }

  /** Null: the token is for nobody to see. */
  @Override
  public Object getCredentials() {
    return null;
  }

  // (one is another where the tokens are, whatever else it holds)

  @Override
  public boolean equals(Object other) {
    return this == other;
  }

  @Override
  public int hashCode() {
    return System.identityHashCode(this);
  }
}
