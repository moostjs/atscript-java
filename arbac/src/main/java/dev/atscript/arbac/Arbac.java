package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The roles of an application, and what they allow. A rule that denies something wins over all that
 * allow it; without a rule nothing is allowed.
 */
public final class Arbac<A> {
  private static final System.Logger LOG = System.getLogger(Arbac.class.getName());

  /** (names of resources and actions can come from requests: no more than this is kept) */
  private static final int MOST_KEPT = 10_000;

  private final Map<String, Compiled<A>> roles = new LinkedHashMap<>();
  private final Set<String> missing = ConcurrentHashMap.newKeySet();

  public Arbac(Collection<Role<A>> roles) {
    for (Role<A> role : roles) {
      if (this.roles.put(role.id, new Compiled<>(role)) != null) {
        throw new IllegalArgumentException("There are two roles \"" + role.id + "\"");
      }
    }
  }

  @SafeVarargs
  @SuppressWarnings("varargs")
  public static <A> Arbac<A> of(Role<A>... roles) {
    return new Arbac<>(List.of(roles));
  }

  /** The names of the roles there are. */
  public Set<String> roles() {
    return Set.copyOf(roles.keySet());
  }

  /** What the subject may do of an action, or null if nothing. */
  public Grant evaluate(String resource, String action, Subject<A> subject) {
    return evaluate(resource, action, subject, path -> List.of(), grant -> {});
  }

  /**
   * {@code children}: as in {@link Projection#intersect}, for a credential that hides fields. {@code
   * check}: looks at what the roles say before that is one.
   */
  Grant evaluate(
      String resource,
      String action,
      Subject<A> subject,
      Function<String, List<String>> children,
      Consumer<Grant> check) {
    Grant full =
        evaluate(resource, action, subject.roles(), subject.id(), subject.attributes());
    if (full != null) {
      check.accept(full);
    }
    Subject.Narrowing<A> narrowing = subject.narrowing();
    if (full == null || narrowing == null) {
      return full;
    }
    List<String> named = narrowing.roles();
    List<String> own =
        named == null
            ? subject.roles()
            : narrowing.viewAs()
                ? named.stream().distinct().filter(roles::containsKey).toList()
                : subject.effectiveRoles();
    Grant narrowed =
        evaluate(
            resource,
            action,
            own,
            subject.id(),
            narrowing.attributes() == null
                ? subject.attributes()
                : Subject.once(() -> narrowing.attributes().apply(subject.attributes().get())));
    if (narrowed == null) {
      return null;
    }
    check.accept(narrowed);
    return full.and(narrowed, children);
  }

  private Grant evaluate(
      String resource, String action, List<String> names, String id, Supplier<A> attributes) {
    List<Match<A>> matches = new ArrayList<>();
    for (String name : names) {
      Compiled<A> role = roles.get(name);
      if (role == null) {
        if (missing.size() < MOST_KEPT && missing.add(name)) {
          LOG.log(System.Logger.Level.WARNING, "There is no role \"{0}\", but a user has it", name);
        }
        continue;
      }
      Match<A> match = role.match(resource, action);
      if (match.denied) {
        return null;
      }
      matches.add(match);
    }
    List<Scope> scopes = new ArrayList<>();
    for (Match<A> match : matches) {
      for (Rule<A> rule : match.allowing) {
        Scope scope = rule.isUnlimited() ? Scope.ALL : rule.scope().of(attributes.get(), id);
        if (scope != null) {
          scopes.add(scope);
        }
      }
    }
    return scopes.isEmpty() ? null : new Grant(scopes);
  }

  private record Match<A>(boolean denied, List<Rule<A>> allowing) {}

  private record Key(String resource, String action) {}

  /** A role that knows by now which of its rules are about what. */
  private static final class Compiled<A> {
    private record Line<A>(Pattern resource, Pattern action, Rule<A> rule) {}

    private final List<Line<A>> lines;
    private final Map<Key, Match<A>> matches = new ConcurrentHashMap<>();

    Compiled(Role<A> role) {
      this.lines =
          role.rules.stream()
              .map(
                  rule ->
                      new Line<>(
                          Rule.pattern(rule.resource()), Rule.pattern(rule.action()), rule))
              .toList();
    }

    Match<A> match(String resource, String action) {
      Key key = new Key(resource, action);
      Match<A> known = matches.get(key);
      if (known == null) {
        List<Rule<A>> about =
            lines.stream()
                .filter(
                    line ->
                        line.resource.matcher(resource).matches()
                            && line.action.matcher(action).matches())
                .map(Line::rule)
                .toList();
        known =
            new Match<>(
                about.stream().anyMatch(Rule::denies),
                about.stream().filter(rule -> !rule.denies()).toList());
        if (matches.size() < MOST_KEPT) {
          matches.put(key, known);
        }
      }
      return known;
    }
  }
}
