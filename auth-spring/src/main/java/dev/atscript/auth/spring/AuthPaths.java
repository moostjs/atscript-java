package dev.atscript.auth.spring;

import jakarta.servlet.http.HttpServletRequest;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.List;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.http.HttpMethod;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Where the endpoints of the app's {@link AtAuthController} are. */
final class AuthPaths implements SmartInitializingSingleton {
  /** An endpoint for those who are not signed in. */
  @Retention(RetentionPolicy.RUNTIME)
  @interface Open {}

  private final ObjectProvider<RequestMappingHandlerMapping> mappings;
  private final SessionCookies cookies;
  private volatile List<RequestMatcher> open = List.of();

  AuthPaths(ObjectProvider<RequestMappingHandlerMapping> mappings, SessionCookies cookies) {
    this.mappings = mappings;
    this.cookies = cookies;
  }

  @Override
  public void afterSingletonsInstantiated() {
    List<RequestMatcher> found = new ArrayList<>();
    List<String> refresh = new ArrayList<>();
    mappings.stream()
        .flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream())
        .filter(one -> AtAuthController.class.isAssignableFrom(one.getValue().getBeanType()))
        .forEach(
            one -> {
              // (not what the app adds to the controller, or puts in place of ours)
              if (one.getValue().getMethod().getAnnotation(Open.class) == null) {
                return;
              }
              for (String path : one.getKey().getPatternValues()) {
                for (RequestMethod method : one.getKey().getMethodsCondition().getMethods()) {
                  found.add(
                      PathPatternRequestMatcher.withDefaults()
                          .matcher(HttpMethod.valueOf(method.name()), path));
                }
                if (one.getValue().getMethod().getName().equals("refresh")) {
                  refresh.add(path);
                }
              }
            });
    if (refresh.size() > 1) {
      throw new IllegalStateException(
          "There are several places for refresh tokens, and a cookie is for one: " + refresh);
    }
    refresh.forEach(cookies::refreshPath);
    open = List.copyOf(found);
  }

  boolean open(HttpServletRequest request) {
    return open.stream().anyMatch(one -> one.matches(request));
  }
}
