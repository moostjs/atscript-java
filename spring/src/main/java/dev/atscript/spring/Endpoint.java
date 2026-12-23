package dev.atscript.spring;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.Set;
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
    private record Instead(Object controller, String endpoint) {}

    private static final ThreadLocal<Instead> INSTEAD = new ThreadLocal<>();
    private static final Set<String> READS =
        Set.of(TableGuard.QUERY, "pages", "geo", TableGuard.ONE, "getOneComposite");
    private static final Set<String> WRITES =
        Set.of("insert", "update", "replace", "remove", "removeComposite");
    private static final Set<String> TELLS =
        Set.of(TableGuard.META, "metaForm", TableGuard.ACTIONS);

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
      String asked = asked(controller);
      return asked == null ? TableGuard.QUERY : asked;
    }

    private static String asked(Object controller) {
      Instead instead = INSTEAD.get();
      if (instead != null && instead.controller == controller) {
        return instead.endpoint;
      }
      RequestAttributes request = RequestContextHolder.getRequestAttributes();
      Object handler =
          request == null
              ? null
              : request.getAttribute(
                  HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, RequestAttributes.SCOPE_REQUEST);
      return handler instanceof HandlerMethod method && TableGuard.controller(method) == controller
          ? name(method)
          : null;
    }

    /**
     * Does what an endpoint does. The application may call it from another one: what may be done there
     * says what is allowed here only for an endpoint of its own in the same controller, and among
     * those that write, or that read rows. Else it is as if this one had been asked.
     */
    static <T> T doing(Object controller, String endpoint, Supplier<T> work) {
      String asked = asked(controller);
      return as(controller, asked != null && covers(asked, endpoint) ? asked : endpoint, work);
    }

    private static boolean covers(String asked, String endpoint) {
      if (WRITES.contains(asked)) {
        return WRITES.contains(endpoint);
      }
      if (READS.contains(asked)) {
        return READS.contains(endpoint);
      }
      return !TELLS.contains(asked) || asked.equals(endpoint);
    }

    /** Does something as if another endpoint were asked. */
    static <T> T as(Object controller, String endpoint, Supplier<T> work) {
      Instead before = INSTEAD.get();
      INSTEAD.set(new Instead(controller, endpoint));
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
