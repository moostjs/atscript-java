package dev.atscript.arbac.spring;

import dev.atscript.arbac.Arbac;
import dev.atscript.spring.AtscriptAutoConfiguration;
import dev.atscript.spring.OfflineOwner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * Has the roles of the app, a bean of type {@link Arbac}, decide what requests may do. Without such a
 * bean the app does not start: nothing would be allowed.
 */
@AutoConfiguration(before = AtscriptAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class ArbacAutoConfiguration {
  /** (that the roles are for what is known about the users, the app takes care of) */
  @SuppressWarnings({"rawtypes", "unchecked"})
  @Bean
  CurrentAccess<?> atscriptAccess(
      ObjectProvider<Arbac<?>> roles, ObjectProvider<CurrentSubject<?>> subject) {
    Arbac<?> arbac = roles.getIfAvailable();
    if (arbac == null) {
      throw new IllegalStateException(
          "atscript-arbac-spring-boot-starter needs the roles of the app: declare a bean of type"
              + " dev.atscript.arbac.Arbac");
    }
    CurrentSubject<?> who = subject.getIfAvailable();
    if (who == null) {
      throw new IllegalStateException(
          "atscript-arbac-spring-boot-starter needs to know who is signed in: add Spring Security,"
              + " or declare a bean of type dev.atscript.arbac.spring.CurrentSubject");
    }
    return new CurrentAccess(arbac, who);
  }

  @Bean
  ArbacGuard atscriptArbac(CurrentAccess<?> access) {
    return new ArbacGuard(access);
  }

  /** Rows a browser keeps are those of the user the roles are asked about. */
  @Bean
  @ConditionalOnMissingBean
  OfflineOwner atscriptOfflineOwner(CurrentAccess<?> access) {
    return access::userId;
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(SecurityContextHolder.class)
  static class Security {
    @Bean
    @ConditionalOnMissingBean(CurrentSubject.class)
    SecuritySubject atscriptSubject() {
      return new SecuritySubject();
    }
  }
}
