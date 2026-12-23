package dev.atscript.arbac.spring;

import dev.atscript.arbac.Subject;

/**
 * Says who the current request is from. Without a bean of it that is the user of Spring Security: by
 * its name, with those of its authorities that start with {@code ROLE_} as roles, and with the {@code
 * Authentication} for what is known about it. An app declares one for roles from elsewhere:
 *
 * <pre>{@code
 * @Bean
 * CurrentSubject<Staff> currentSubject(Rows<Staff> staff) {
 *   return () -> {
 *     Authentication user = SecurityContextHolder.getContext().getAuthentication();
 *     return staff.first(Map.of("email", user.getName()))
 *         .map(one -> new Subject<>(one.id().toString(), one.roles(), () -> one))
 *         .orElse(null);
 *   };
 * }
 * }</pre>
 *
 * <p>It is asked once for each request that roles decide about.
 *
 * @param <A> what is known about a user: the type the roles of the app are for
 */
@FunctionalInterface
public interface CurrentSubject<A> {
  /** Null when nobody is signed in: the request is answered with 401. */
  Subject<A> get();
}
