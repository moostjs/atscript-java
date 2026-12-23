package dev.atscript.arbac.spring;

import dev.atscript.arbac.Subject;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

/** The user of Spring Security. */
final class SecuritySubject implements CurrentSubject<Authentication> {
  private static final String ROLE = "ROLE_";

  @Override
  public Subject<Authentication> get() {
    Authentication user = SecurityContextHolder.getContext().getAuthentication();
    return user == null || !user.isAuthenticated() || user instanceof AnonymousAuthenticationToken
        ? null
        : new Subject<>(
            user.getName(),
            user.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .filter(name -> name != null && name.startsWith(ROLE))
                .map(name -> name.substring(ROLE.length()))
                .toList(),
            () -> user);
  }
}
