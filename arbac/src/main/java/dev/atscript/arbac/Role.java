package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * A role, and what it allows. {@code A} is what the application knows about its users, for scopes
 * that depend on it:
 *
 * <pre>{@code
 * Role<Staff> agent = Role.<Staff>named("agent")
 *     .allow("reports", "export")
 *     .use(Access.<Staff>to("tickets")
 *         .scope(staff -> Scope.where(Map.of("teamId", staff.teamId())))
 *         .read()
 *         .write(Access.Op.INSERT, Access.Op.UPDATE)
 *         .actions("close"))
 *     .deny("tickets", "purge");
 * }</pre>
 */
public final class Role<A> {
  final String id;
  final List<Rule<A>> rules;

  private Role(String id, List<Rule<A>> rules) {
    this.id = id;
    this.rules = List.copyOf(rules);
  }

  public static <A> Role<A> named(String id) {
    if (id.isBlank()) {
      throw new IllegalArgumentException("A role has a name");
    }
    return new Role<>(id, List.of());
  }

  /** Allows an action without limits. */
  public Role<A> allow(String resource, String action) {
    return with(List.of(Rule.of(resource, action)));
  }

  /** Allows an action as far as the scope for the user goes; not at all where that is null. */
  public Role<A> allow(String resource, String action, Function<A, Scope> scope) {
    return allow(resource, action, (user, id) -> scope.apply(user));
  }

  public Role<A> allow(String resource, String action, Rule.Scoping<A> scope) {
    return with(List.of(new Rule<>(resource, action, scope)));
  }

  /** Denies an action to everyone with this role, whatever their other roles allow. */
  public Role<A> deny(String resource, String action) {
    return with(List.of(new Rule<>(resource, action, null)));
  }

  /** Allows what is described elsewhere, for several roles. */
  public Role<A> use(Access<A> access) {
    return with(access.rules());
  }

  private Role<A> with(List<Rule<A>> more) {
    List<Rule<A>> all = new ArrayList<>(rules);
    all.addAll(more);
    return new Role<>(id, all);
  }
}
