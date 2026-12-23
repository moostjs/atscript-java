package dev.atscript.arbac;

import java.util.Collection;
import java.util.List;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Who asks: a user, and the credential they came with.
 *
 * @param id the id of the user
 * @param roles the names of their roles
 * @param attributes what else is known about them. Asked only when a scope depends on it
 * @param narrowing how much less than the user the credential may do, or null
 */
public record Subject<A>(
    String id, List<String> roles, Supplier<A> attributes, Narrowing<A> narrowing) {
  public Subject {
    roles = List.copyOf(roles);
    attributes = once(attributes);
  }

  public Subject(String id, Collection<String> roles, Supplier<A> attributes) {
    this(id, List.copyOf(roles), attributes, null);
  }

  /**
   * What a credential, such as an API key, takes away from its user. It can never add anything: what
   * the user may not do, it may not either.
   *
   * @param roles the roles it is for, of those the user has; null for all of them. Empty is none
   * @param attributes changes what is known about the user, or null
   * @param viewAs whether {@code roles} may name roles the user does not have, to see what those
   *     allow. Still no more than the user may do themselves
   */
  public record Narrowing<A>(List<String> roles, UnaryOperator<A> attributes, boolean viewAs) {}

  /** The same user with a credential that may do less. */
  public Subject<A> narrowed(Narrowing<A> narrowing) {
    return new Subject<>(id, roles, attributes, narrowing);
  }

  /** The roles that count for this request. Decide by these, not by {@link #roles()}. */
  public List<String> effectiveRoles() {
    return narrowing == null || narrowing.roles() == null
        ? roles
        : roles.stream().filter(narrowing.roles()::contains).toList();
  }

  /** Asks only once, if at all. */
  static <A> Supplier<A> once(Supplier<A> supplier) {
    return new Supplier<>() {
      private A value;
      private boolean known;

      @Override
      public synchronized A get() {
        if (!known) {
          value = supplier.get();
          known = true;
        }
        return value;
      }
    };
  }
}
