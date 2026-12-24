package dev.atscript.auth.spring;

import dev.atscript.auth.Session;
import java.util.Collection;
import org.springframework.security.core.GrantedAuthority;

/**
 * What Spring Security is told a user may do, as {@code ROLE_ADMIN}. A bean of this type is asked with each
 * request. An app with {@code atscript-arbac-spring-boot-starter} needs none: it reads the roles itself.
 */
@FunctionalInterface
public interface SessionAuthorities {
  Collection<? extends GrantedAuthority> of(Session session);
}
