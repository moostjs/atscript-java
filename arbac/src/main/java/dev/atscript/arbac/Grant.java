package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * What someone may do, all in all: the scopes of the rules that allow it, together. Each role adds to
 * what the others allow.
 */
public final class Grant {
  /** Without limits. */
  public static final Grant ALL = new Grant(List.of(Scope.ALL));

  private final List<Scope> scopes;
  private final Map<String, Object> filter;
  private final Map<String, Object> check;
  private final Projection projection;
  private final Controls controls;
  private final Set<String> writes;
  private final Map<String, Object> set;
  private final Set<String> nestedWrites;
  private final Map<String, Grant> related = new ConcurrentHashMap<>();

  Grant(Collection<Scope> scopes) {
    if (scopes.isEmpty()) {
      throw new IllegalArgumentException("Without a scope nothing is allowed");
    }
    this.scopes = List.copyOf(scopes);
    this.filter = Conditions.either(each(scope -> Conditions.orNull(scope.filter), Map.of()));
    this.check =
        Conditions.either(
            each(
                scope -> Conditions.orNull(scope.check == null ? scope.filter : scope.check),
                Map.of()));
    this.projection = Projection.union(each(scope -> scope.projection, null));
    this.controls = Controls.union(each(scope -> scope.controls, null));
    this.writes = union(Grant::written);
    Map<String, Object> set = new LinkedHashMap<>();
    this.scopes.forEach(scope -> set.putAll(scope.set));
    this.set = Collections.unmodifiableMap(set);
    Set<String> nested = union(scope -> scope.nestedWrites);
    this.nestedWrites = nested == null ? Set.of() : nested;
  }

  /** The fields a scope lets one write, and the relations it lets one write through. */
  private static Set<String> written(Scope scope) {
    if (scope.writes == null || scope.nestedWrites == null || scope.nestedWrites.isEmpty()) {
      return scope.writes;
    }
    Set<String> out = new LinkedHashSet<>(scope.writes);
    Set<String> named = tops(scope.writes);
    for (String relation : scope.nestedWrites) {
      if (relation.indexOf('.') < 0 && !named.contains(relation)) {
        out.add(relation);
      }
    }
    return out;
  }

  private static Set<String> tops(Set<String> paths) {
    Set<String> out = new HashSet<>();
    paths.forEach(path -> out.add(top(path)));
    return out;
  }

  private static String top(String path) {
    int dot = path.indexOf('.');
    return dot < 0 ? path : path.substring(0, dot);
  }

  private <T> List<T> each(Function<Scope, T> part, T missing) {
    List<T> out = new ArrayList<>();
    for (Scope scope : scopes) {
      T value = part.apply(scope);
      out.add(value == null ? missing : value);
    }
    return out;
  }

  /** (null where no scope says anything) */
  private Set<String> union(Function<Scope, Set<String>> part) {
    Set<String> out = null;
    for (Scope scope : scopes) {
      Set<String> names = part.apply(scope);
      if (names != null) {
        out = out == null ? new LinkedHashSet<>() : out;
        out.addAll(names);
      }
    }
    return out == null ? null : Collections.unmodifiableSet(out);
  }

  /** Several as one: what any of them allows. */
  static Grant either(List<Grant> all) {
    return all.size() == 1
        ? all.get(0)
        : new Grant(all.stream().flatMap(grant -> grant.scopes.stream()).toList());
  }

  /** The same for all rows. */
  Grant ofAllRows() {
    return new Grant(
        scopes.stream()
            .map(
                scope ->
                    new Scope(
                        null, null, scope.projection, scope.writes, scope.set, scope.controls,
                        scope.nestedWrites, scope.refs, scope.related, scope.inherits))
            .toList());
  }

  List<Scope> scopes() {
    return scopes;
  }

  /** The condition rows meet, or null for all rows. */
  public Map<String, Object> filter() {
    return filter;
  }

  /** The condition rows must meet once they are written, or null for none. */
  public Map<String, Object> check() {
    return check;
  }

  /** The fields there are. */
  public Projection projection() {
    return projection;
  }

  /** The fields that can be written, and the relations rows can be written through; null for all. */
  public Set<String> writes() {
    return writes;
  }

  /** The values written rows get, by field. */
  public Map<String, Object> set() {
    return set;
  }

  public Controls controls() {
    return controls;
  }

  /** The relations rows can be written through. */
  public Set<String> nestedWrites() {
    return nestedWrites;
  }

  /**
   * The references that are checked: those every scope checks, as one that does not allows any.
   *
   * @param fields gives the fields a name in {@link Scope#checkRefs(String...)} stands for
   * @param all all fields that refer to rows
   */
  Set<String> refs(Function<String, String> fields, Set<String> all) {
    Set<String> out = new TreeSet<>(all);
    for (Scope scope : scopes) {
      if (!scope.refs.all()) {
        Set<String> named = new HashSet<>();
        scope.refs.names().forEach(name -> named.add(fields.apply(name)));
        out.retainAll(named);
      }
    }
    return out;
  }

  /** The relations some role says something about. */
  Set<String> relations() {
    Set<String> out = new LinkedHashSet<>();
    scopes.forEach(scope -> out.addAll(scope.related.keySet()));
    return out;
  }

  /** What the roles say about the rows of a relation, or null for nothing. */
  Grant related(String relation) {
    return related.computeIfAbsent(
        relation,
        name -> {
          List<Scope> said =
              scopes.stream()
                  .filter(scope -> scope.related.containsKey(name))
                  .map(scope -> scope.related.get(name))
                  .toList();
          return said.isEmpty() ? null : new Grant(said);
        });
  }

  /** Whether what someone may read of the table itself counts too. */
  boolean inherits() {
    return scopes.stream().anyMatch(scope -> scope.inherits);
  }

  /**
   * The same for a table without these fields, which only a view of it has; null if nothing is left. A
   * scope with a condition on one of them does not count.
   */
  Grant without(Set<String> fields, Set<String> identifiers) {
    List<Scope> out = new ArrayList<>();
    for (Scope scope : scopes) {
      if (Conditions.names(scope.filter, fields)) {
        continue;
      }
      List<String> kept =
          scope.projection.paths.stream()
              .filter(path -> !Projection.covers(fields, path))
              .toList();
      boolean only = scope.projection.mode == Projection.Mode.ONLY;
      Projection projection =
          only
              ? Projection.only(kept.isEmpty() ? identifiers : kept)
              : Projection.except(kept);
      if (!only || !kept.isEmpty() || !identifiers.isEmpty()) {
        out.add(
            new Scope(
                scope.filter, scope.check, projection, scope.writes, scope.set, scope.controls,
                scope.nestedWrites, scope.refs, scope.related, scope.inherits));
      }
    }
    return out.isEmpty() ? null : new Grant(out);
  }

  /**
   * What both allow: for a credential that is to do less than its user.
   *
   * @param children as in {@link Projection#intersect}
   */
  Grant and(Grant other, Function<String, List<String>> children) {
    Projection shown = Projection.intersect(projection, other.projection, children);
    Conditions.Rows theirs = other.rows();
    if (shown == null) {
      // (no field is left, so no row is either)
      theirs = theirs.and(new Conditions.Rows(Conditions.NOTHING, null));
      shown = projection;
    }
    Conditions.Rows rows = rows().and(theirs);
    Set<String> written = writes == null ? other.writes : writes;
    if (writes != null && other.writes != null) {
      written = new TreeSet<>(writes);
      written.retainAll(other.writes);
    }
    Set<String> nested = new TreeSet<>(nestedWrites);
    nested.retainAll(other.nestedWrites);
    if (written != null) {
      Set<String> named = tops(written);
      nested.removeIf(relation -> !named.contains(top(relation)));
    }
    Map<String, Object> values = new LinkedHashMap<>(other.set);
    values.putAll(set);
    Map<String, Scope> both = new LinkedHashMap<>();
    Set<String> names = new LinkedHashSet<>(relations());
    names.addAll(other.relations());
    for (String name : names) {
      both.put(name, related(name, other));
    }
    return new Grant(
        List.of(
            new Scope(
                rows.filter(),
                rows.check(),
                shown,
                written,
                Collections.unmodifiableMap(values),
                Controls.intersect(controls, other.controls),
                nested,
                refs(other),
                Collections.unmodifiableMap(both),
                false)));
  }

  private Conditions.Rows rows() {
    boolean own = scopes.stream().anyMatch(scope -> scope.check != null);
    return new Conditions.Rows(filter, own ? check == null ? Map.of() : check : null);
  }

  private Scope related(String name, Grant other) {
    Grant mine = related(name);
    Grant theirs = other.related(name);
    Scope both =
        (mine == null ? ALL : mine)
            .and(theirs == null ? ALL : theirs, path -> List.of())
            .scopes
            .get(0);
    boolean inherits =
        mine == null || theirs == null || mine.inherits() || theirs.inherits();
    return new Scope(
        both.filter, both.check, both.projection, both.writes, both.set, both.controls,
        both.nestedWrites, both.refs, both.related, inherits);
  }

  /** A reference that either checks is checked. */
  private Scope.Refs refs(Grant other) {
    Scope.Refs mine = checked();
    Scope.Refs theirs = other.checked();
    if (mine.all() || theirs.all()) {
      return Scope.Refs.ALL;
    }
    Set<String> names = new TreeSet<>(mine.names());
    names.addAll(theirs.names());
    return new Scope.Refs(false, names);
  }

  private Scope.Refs checked() {
    Set<String> names = null;
    for (Scope scope : scopes) {
      if (!scope.refs.all()) {
        if (names == null) {
          names = new TreeSet<>(scope.refs.names());
        } else {
          names.retainAll(scope.refs.names());
        }
      }
    }
    return names == null ? Scope.Refs.ALL : new Scope.Refs(false, names);
  }
}
