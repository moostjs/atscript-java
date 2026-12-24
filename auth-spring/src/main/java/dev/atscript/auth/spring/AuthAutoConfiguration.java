package dev.atscript.auth.spring;

import dev.atscript.auth.Sessions;
import dev.atscript.spring.AtscriptAutoConfiguration;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Has Spring Security know the users of an app with beans of type {@link Sessions} and {@link
 * dev.atscript.auth.Users}. Without a {@link SecurityFilterChain} of the app, every request needs someone
 * signed in, but those of an {@link AtAuthController}.
 */
@AutoConfiguration(
    after = AtscriptAutoConfiguration.class,
    beforeName = "org.springframework.boot.security.autoconfigure.web.servlet.ServletWebSecurityAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@EnableConfigurationProperties(AuthProperties.class)
public class AuthAutoConfiguration {
  @Bean
  @ConditionalOnMissingBean
  SessionCookies atscriptSessionCookies(AuthProperties properties) {
    return new SessionCookies(properties);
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

  @Bean
  AuthPaths atscriptAuthPaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings, SessionCookies cookies) {
    return new AuthPaths(mappings, cookies);
  }
}
