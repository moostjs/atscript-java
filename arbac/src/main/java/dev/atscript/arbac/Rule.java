package dev.atscript.arbac;

import java.util.regex.Pattern;

/**
 * Allows an action on a resource, or denies it. In both names {@code *} stands for a part without a
 * dot, and {@code **} for anything.
 *
 * @param scope how far it is allowed, or null for a rule that denies
 */
public record Rule<A>(String resource, String action, Scoping<A> scope) {
  /** How far a rule allows something to a user. */
  @FunctionalInterface
  public interface Scoping<A> {
    /** The scope for this user; null if the rule does not allow them anything. */
    Scope of(A user, String id);
  }

  /** Without limits, whoever it is. */
  static <A> Rule<A> of(String resource, String action) {
    return new Rule<>(resource, action, unlimited());
  }

  @SuppressWarnings("unchecked")
  static <A> Scoping<A> unlimited() {
    return (Scoping<A>) UNLIMITED;
  }

  private static final Scoping<Object> UNLIMITED = (user, id) -> Scope.ALL;

  /** Whether nothing has to be known about the user. */
  boolean isUnlimited() {
    return scope == UNLIMITED;
  }

  boolean denies() {
    return scope == null;
  }

  static Pattern pattern(String name) {
    StringBuilder out = new StringBuilder();
    int from = 0;
    for (int star = name.indexOf('*'); star >= 0; star = name.indexOf('*', from)) {
      out.append(Pattern.quote(name.substring(from, star)));
      boolean two = name.startsWith("**", star);
      out.append(two ? ".*" : "[^.]*");
      from = star + (two ? 2 : 1);
    }
    // (a line break is a character like any other)
    return Pattern.compile(out + Pattern.quote(name.substring(from)), Pattern.DOTALL);
  }
}
