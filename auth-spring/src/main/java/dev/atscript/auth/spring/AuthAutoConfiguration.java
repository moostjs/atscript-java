package dev.atscript.auth.spring;

import dev.atscript.auth.Passkeys;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.Users;
import dev.atscript.spring.AtscriptAutoConfiguration;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Has Spring Security know the users of an app with beans of type {@link Sessions} and {@link
 * dev.atscript.auth.Users}. Without a {@link SecurityFilterChain} of the app, every request needs someone
 * signed in, but those of an {@link AtAuthController}.
 */
@AutoConfiguration(
    after = AtscriptAutoConfiguration.class,
    beforeName = {
      "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration",
      "org.springframework.boot.security.autoconfigure.UserDetailsServiceAutoConfiguration"
    })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(AuthProperties.class)
public class AuthAutoConfiguration {
  @Bean
  @ConditionalOnMissingBean
  SessionCookies atscriptSessionCookies(AuthProperties properties) {
    return new SessionCookies(properties);
  }

  /** (before the roles are asked about the user) */
  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE)
  @ConditionalOnBean(Sessions.class)
  SessionCheck atscriptSessionCheck(
      Sessions sessions, SessionCookies cookies, ObjectProvider<SessionAuthorities> authorities, AuthPaths paths) {
    return new SessionCheck(sessions, cookies, authorities, paths);
  }

  @Bean
  @ConditionalOnBean(Sessions.class)
  @ConditionalOnMissingBean(SecurityFilterChain.class)
  SecurityFilterChain atscriptSecurity(HttpSecurity http, AuthPaths paths) {
    return http.with(new AtscriptSignIn(), signIn -> {})
        .authorizeHttpRequests(
            all ->
                all.dispatcherTypeMatchers(DispatcherType.ERROR)
                    .permitAll()
                    .requestMatchers(paths::open)
                    .permitAll()
                    .anyRequest()
                    .authenticated())
        .build();
  }

  /** (or Spring Boot makes a user of its own, and writes the password to the log) */
  @Bean
  @ConditionalOnBean(Sessions.class)
  @ConditionalOnMissingBean({
    UserDetailsService.class,
    AuthenticationProvider.class,
    AuthenticationManager.class,
    AuthenticationManagerResolver.class
  })
  UserDetailsService atscriptNoOtherUsers() {
    return name -> {
      throw new UsernameNotFoundException("Users are in dev.atscript.auth.Users");
    };
  }

  /** Passkeys, for an app that names its domain. For its own pages too, as a list of them in a profile. */
  @Bean
  @ConditionalOnBean(Users.class)
  @ConditionalOnMissingBean
  @ConditionalOnProperty("atscript.auth.passkeys.rp-id")
  Passkeys<?> atscriptPasskeys(
      Users<?> users,
      AuthProperties properties,
      ObjectProvider<Counters> counters,
      @Value("${spring.application.name:}") String name) {
    Counters uses = counters.getIfAvailable(() -> new MemoryCounters(users.clock(), 50_000));
    String issuer = properties.issuer() == null ? name : properties.issuer();
    return Passkeys.of(users, properties.passkeys().site(issuer), uses::hit);
  }

  @Bean
  @ConditionalOnBean(Users.class)
  @ConditionalOnMissingBean
  @ConditionalOnProperty("atscript.auth.recovery-codes")
  RecoveryCodes<?> atscriptRecoveryCodes(Users<?> users) {
    return RecoveryCodes.of(users);
  }

  @Bean
  AuthPaths atscriptAuthPaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings, SessionCookies cookies) {
    return new AuthPaths(mappings, cookies);
  }
}
