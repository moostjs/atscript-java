package dev.atscript.spring;

/**
 * Who is signed in, for browsers that keep rows for the time without a network ({@code
 * @db.http.offline}). A bean of this type names the user for all tables and lists of the app:
 *
 * <pre>{@code
 * @Bean
 * OfflineOwner offlineOwner() {
 *   return () -> {
 *     Authentication user = SecurityContextHolder.getContext().getAuthentication();
 *     return user == null ? null : user.getName();
 *   };
 * }
 * }</pre>
 *
 * <p>A browser gets only a hash of it, with {@code /meta} and with the rows it may keep. When it gets
 * rows of somebody else than those it has kept, it deletes these. The starter for roles brings a bean
 * that gives the id of the user. Without one the server names nobody, and the app in the browser alone
 * says who is signed in.
 */
@FunctionalInterface
public interface OfflineOwner {
  /**
   * What tells the user of the current request from others: the id, together with the tenant where one
   * address serves the rows of several. Null for nobody.
   */
  String current();
}
