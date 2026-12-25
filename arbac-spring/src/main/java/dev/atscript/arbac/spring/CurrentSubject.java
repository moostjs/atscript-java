package dev.atscript.arbac.spring;

import dev.atscript.AtModel;
import dev.atscript.arbac.Subject;
import dev.atscript.arbac.UserTable;

/**
 * Says who the current request is from. Without a bean of it that is the user of Spring Security: by
 * its name, with those of its authorities that start with {@code ROLE_} as roles, and with the {@code
 * Authentication} for what is known about it. An app declares one for roles from elsewhere:
 *
 * <pre>{@code
 * @Bean
 * CurrentSubject<Staff> currentSubject(Database database) {
 *   return CurrentSubject.in(new UserTable<>(Staff.TYPE, database));
 * }
 * }</pre>
 *
 * <p>It is asked once for each request that roles decide about.
 *
 * @param <A> what is known about a user: the type the roles of the app are for
 */
@FunctionalInterface
public interface CurrentSubject<A> {
  /**
   * Null when nobody is signed in, or the user is not there any more: the request is answered with 401. What
   * it throws is an error of the server.
   */
  Subject<A> get();

  /** The user in a table with the name that Spring Security knows them by. */
  static <T extends AtModel> CurrentSubject<T> in(UserTable<T> users) {
    CurrentSubject<?> signedIn = new SecuritySubject();
    return () -> {
      Subject<?> user = signedIn.get();
      return user == null ? null : users.find(user.id());
    };
  }
}
