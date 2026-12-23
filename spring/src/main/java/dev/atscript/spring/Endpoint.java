package dev.atscript.spring;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.function.Supplier;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/** What an endpoint of a table or a list is called where a {@link TableGuard} decides about it. */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@interface Endpoint {
  String value();

  /** Tells which endpoint of a controller is asked. */
  final class Now {
    private static final ThreadLocal<String> INSTEAD = new ThreadLocal<>();

    private Now() {}

    static String name(HandlerMethod method) {
      Endpoint own = AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), Endpoint.class);
      if (own != null) {
        return own.value();
      }
      AtAction action =
          AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), AtAction.class);
      return action == null ? method.getMethod().getName() : action.value();
    }

    /** The endpoint the request is for; where that is one of another controller, it reads rows. */
    static String of(Object controller) {
      if (INSTEAD.get() != null) {
        return INSTEAD.get();
      }
      RequestAttributes request = RequestContextHolder.getRequestAttributes();
      Object handler =
          request == null
              ? null
              : request.getAttribute(
                  HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
      return handler instanceof HandlerMethod method && TableGuard.controller(method) == controller
          ? name(method)
          : TableGuard.QUERY;
    }

    /** Does something as if another endpoint were asked. */
    static <T> T as(String endpoint, Supplier<T> work) {
      String before = INSTEAD.get();
      INSTEAD.set(endpoint);
      try {
        return work.get();
      } finally {
        if (before == null) {
          INSTEAD.remove();
        } else {
          INSTEAD.set(before);
        }
      }
    }
  }
}
