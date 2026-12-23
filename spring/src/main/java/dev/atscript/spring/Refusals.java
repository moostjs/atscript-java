package dev.atscript.spring;

import dev.atscript.db.RequestException;
import java.util.Set;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.util.ClassUtils;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ResponseStatus;

/** Tells the exceptions by which an app refuses a user from others. */
final class Refusals {
  private static final Set<Integer> STATUSES = Set.of(401, 403);
  private static final boolean SECURITY =
      ClassUtils.isPresent(
          "org.springframework.security.access.AccessDeniedException",
          Refusals.class.getClassLoader());

  private Refusals() {}

  static boolean is(RuntimeException e) {
    ResponseStatus annotated =
        AnnotatedElementUtils.findMergedAnnotation(e.getClass(), ResponseStatus.class);
    int status =
        e instanceof RequestException refused
            ? refused.status()
            : e instanceof ErrorResponse response
                ? response.getStatusCode().value()
                : annotated == null ? 500 : annotated.code().value();
    return is(status) || SECURITY && Security.refuses(e);
  }

  static boolean is(int status) {
    return STATUSES.contains(status);
  }

  /** (loaded only where Spring Security is) */
  private static final class Security {
    static boolean refuses(RuntimeException e) {
      return e instanceof AccessDeniedException || e instanceof AuthenticationException;
    }
  }
}
