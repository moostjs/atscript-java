package dev.atscript.auth.spring;

import dev.atscript.auth.Sessions;
import dev.atscript.db.RequestException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.ApplicationContext;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.authentication.AnonymousAuthenticationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * The sessions of {@link Sessions} for a security of the app's own:
 *
 * <pre>{@code
 * @Bean
 * SecurityFilterChain security(HttpSecurity http) {
 *   return http.with(new AtscriptSignIn(), signIn -> {})
 *       .authorizeHttpRequests(
 *           all ->
 *               // ("/" is forwarded to index.html, and errors to the error page)
 *               all.dispatcherTypeMatchers(DispatcherType.FORWARD, DispatcherType.ERROR).permitAll()
 *                   .requestMatchers("/auth/**", "/", "/login", "/assets/**").permitAll()
 *                   .anyRequest().authenticated())
 *       .build();
 * }
 * }</pre>
 *
 * <p>There is no HTTP session, and no token against forged requests: the cookies are {@code SameSite}, a
 * request from a page of another site that changes something counts as nobody's, and the endpoints take
 * JSON only, which such a page cannot send. <b>An endpoint of the app that takes a form</b> has to look
 * after that itself, if a page on another subdomain is not to be trusted.
 */
public final class AtscriptSignIn extends AbstractHttpConfigurer<AtscriptSignIn, HttpSecurity> {
  /**
   * (not in {@code init}: by then it may be settled that users are kept in an HTTP session, and whoever
   * signs in there next would go on as the one before)
   */
  @Override
  public void setBuilder(HttpSecurity http) {
    super.setBuilder(http);
    HandlerExceptionResolver answers =
        http.getSharedObject(ApplicationContext.class)
            .getBean("handlerExceptionResolver", HandlerExceptionResolver.class);
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .requestCache(cache -> cache.disable())
        .logout(logout -> logout.disable())
        .exceptionHandling(
            refused ->
                refused
                    .authenticationEntryPoint(
                        (request, response, e) ->
                            answer(answers, request, response, unauthorized(request)))
                    .accessDeniedHandler(
                        (request, response, e) ->
                            answer(
                                answers, request, response,
                                RequestException.forbidden("Forbidden", "FORBIDDEN", null))));
  }

  @Override
  public void configure(HttpSecurity http) {
    ApplicationContext beans = http.getSharedObject(ApplicationContext.class);
    http.addFilterBefore(
        new SessionFilter(
            beans.getBean(Sessions.class),
            beans.getBean(SessionCookies.class),
            beans.getBeanProvider(SessionAuthorities.class).getIfAvailable(() -> one -> List.of())),
        AnonymousAuthenticationFilter.class);
  }

  static RequestException unauthorized(HttpServletRequest request) {
    return request.getAttribute(SessionFilter.REFUSED) == null
        ? RequestException.unauthorized("Unauthorized", "AOOTH_AUTH_REQUIRED")
        : RequestException.unauthorized("Invalid credential", "AOOTH_CREDENTIAL_INVALID");
  }

  /** (as from a controller: in the language of the user) */
  private static void answer(
      HandlerExceptionResolver answers,
      HttpServletRequest request,
      HttpServletResponse response,
      RequestException e)
      throws IOException {
    if (answers.resolveException(request, response, null, e) == null) {
      response.sendError(e.status());
    }
  }
}
