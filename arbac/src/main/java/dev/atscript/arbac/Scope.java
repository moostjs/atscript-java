package dev.atscript.arbac;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How far a role allows something: which rows, which fields, what may be stored and what may be
 * asked. {@link #ALL} is without limits; each method adds one, in a new object:
 *
 * <pre>{@code
 * Scope.where(Map.of("teamId", user.teamId()))
 *     .without("salary")
 *     .writes("title", "status")
 *     .related("comments", Scope.where(Map.of("internal", false)))
 * }</pre>
 *
 * <p>Someone with several roles may do what any of them allows.
 */
public final class Scope {
  /** No limits. */
  public static final Scope ALL =
      new Scope(
          null, null, Projection.ALL, null, Map.of(), Controls.ALL, null, Refs.NONE, Map.of(), false);

  /** Null for all rows. */
  final Map<String, Object> filter;

  /** Null where it is the filter, empty for no check. */
  final Map<String, Object> check;

  final Projection projection;

  /** The fields that may be written, or null for all. */
  final Set<String> writes;

  final Map<String, Object> set;
  final Controls controls;

  /** Null where nothing is said about them, which allows none. */
  final Set<String> nestedWrites;

  final Refs refs;
  final Map<String, Scope> related;

  /**
   * Whether what someone may read of the related table counts too: only a credential, or only its
   * user, said something about the relation.
   */
  final boolean inherits;

  /** The fields referring to other rows that are checked: those of {@code names}, or all. */
  record Refs(boolean all, Set<String> names) {
    static final Refs NONE = new Refs(false, Set.of());
    static final Refs ALL = new Refs(true, Set.of());

    boolean none() {
      return !all && names.isEmpty();
    }
  }

  Scope(
      Map<String, Object> filter,
      Map<String, Object> check,
      Projection projection,
      Set<String> writes,
      Map<String, Object> set,
      Controls controls,
      Set<String> nestedWrites,
      Refs refs,
      Map<String, Scope> related,
      boolean inherits) {
    this.filter = filter;
    this.check = check;
    this.projection = projection;
    this.writes = writes;
    this.set = set;
    this.controls = controls;
    this.nestedWrites = nestedWrites;
    this.refs = refs;
    this.related = related;
    this.inherits = inherits;
  }

  /** Only rows that meet a condition ({@code {"teamId": 7}}). */
  public static Scope where(Map<String, ?> condition) {
    return ALL.and(condition);
  }

  /**
   * Of these, only rows that meet the condition too. Rows outside of it do not exist: they are not
   * found, changed or removed. No row can be stored outside of it either, unless {@link #check} says
   * otherwise.
   */
  public Scope and(Map<String, ?> condition) {
    Map<String, Object> filter = Conditions.both(this.filter, copy(condition));
    return new Scope(
        filter, check, projection, writes, set, controls, nestedWrites, refs, related, inherits);
  }

  /** The condition rows must meet once they are written, if it is not the one for reading them. */
  public Scope check(Map<String, ?> condition) {
    return new Scope(
        filter, copy(condition), projection, writes, set, controls, nestedWrites, refs, related,
        inherits);
  }

  /** Rows may be stored that are then out of reach. */
  public Scope unchecked() {
    return check(Map.of());
  }

  /** Only these fields are there. The key of a row always is. */
  public Scope only(String... fields) {
    if (fields.length == 0) {
      throw new IllegalArgumentException("Name the fields there are");
    }
    return shows(Projection.only(List.of(fields)));
  }

  /** These fields are not there. */
  public Scope without(String... fields) {
    return shows(Projection.except(List.of(fields)));
  }

  private Scope shows(Projection projection) {
    if (this.projection != Projection.ALL) {
      throw new IllegalStateException("The fields are named already: " + this.projection);
    }
    return new Scope(
        filter, check, projection, writes, set, controls, nestedWrites, refs, related, inherits);
  }

  /**
   * Only these fields can be written, {@code "address.city"} for one inside an object; others a client
   * sends are left out, and a replaced row keeps them as they are. Of an object that is replaced only
   * the fields named here change; one the client leaves out stays as a whole. None for a role that may
   * write no field itself, where {@link #set} does.
   */
  public Scope writes(String... fields) {
    return new Scope(
        filter, check, projection, copy(List.of(fields)), set, controls, nestedWrites, refs,
        related, inherits);
  }

  /** The field gets this value in each row written, whatever the client sends. */
  public Scope set(String field, Object value) {
    Map<String, Object> set = new LinkedHashMap<>(this.set);
    set.put(field, value);
    return new Scope(
        filter, check, projection, writes, Collections.unmodifiableMap(set), controls,
        nestedWrites, refs, related, inherits);
  }

  /** A part of queries that is refused: {@code "groupBy"}, {@code "search"}, {@code "with"}. */
  public Scope refuse(String... controls) {
    Controls out = this.controls;
    for (String control : controls) {
      out = out.without(control);
    }
    return controls(out);
  }

  /** Only these relations can be loaded with a row. */
  public Scope loads(String... relations) {
    return controls(controls.only("with", List.of(relations)));
  }

  /** Rows can only be grouped by these fields. */
  public Scope groupsBy(String... fields) {
    return controls(controls.only("groupBy", List.of(fields)));
  }

  private Scope controls(Controls controls) {
    return new Scope(
        filter, check, projection, writes, set, controls, nestedWrites, refs, related, inherits);
  }

  /**
   * The rows a relation leads to. Without it they are what the role may read of the other table
   * itself; if it may not, there is no such relation.
   */
  public Scope related(String relation, Scope scope) {
    Map<String, Scope> related = new LinkedHashMap<>(this.related);
    related.put(relation, scope);
    return new Scope(
        filter, check, projection, writes, set, controls, nestedWrites, refs,
        Collections.unmodifiableMap(related), inherits);
  }

  /**
   * Relations whose rows can be written inside a row of this table. They are written as this scope
   * allows: what the role may do with the other table itself does not matter. {@link #writes} need not
   * name them; if it names a part of one ({@code "author.name"}), only that part is written, and a
   * replaced row cannot hold such rows.
   *
   * <p>Each name stands for one step: those in rows of {@code books} need a name of their own, {@code
   * "books.editor"}. A new or replaced row cannot hold the one it refers to where the field it refers
   * by is not to be written, or has a value by {@link #set}.
   */
  public Scope nestedWrites(String... relations) {
    return new Scope(
        filter, check, projection, writes, set, controls, copy(List.of(relations)), refs, related,
        inherits);
  }

  /** Written rows may only refer to rows the user can read, also to those that are written with them. */
  public Scope checkRefs() {
    return refs(Refs.ALL);
  }

  /** {@link #checkRefs()} for these fields; a relation stands for the field it goes by. */
  public Scope checkRefs(String... fields) {
    return refs(fields.length == 0 ? Refs.NONE : new Refs(false, copy(List.of(fields))));
  }

  private Scope refs(Refs refs) {
    return new Scope(
        filter, check, projection, writes, set, controls, nestedWrites, refs, related, inherits);
  }

  /** The scope of a part of a table, over one for all of it. */
  Scope over(Scope shared) {
    Conditions.Rows rows =
        new Conditions.Rows(shared.filter, shared.check).and(new Conditions.Rows(filter, check));
    return new Scope(
        rows.filter(),
        rows.check(),
        projection == Projection.ALL ? shared.projection : projection,
        writes == null ? shared.writes : writes,
        set.isEmpty() ? shared.set : set,
        controls.none() ? shared.controls : controls,
        nestedWrites == null ? shared.nestedWrites : nestedWrites,
        refs.none() ? shared.refs : refs,
        related.isEmpty() ? shared.related : related,
        false);
  }

  private static Map<String, Object> copy(Map<String, ?> condition) {
    return Collections.unmodifiableMap(new LinkedHashMap<>(condition));
  }

  private static Set<String> copy(Collection<String> names) {
    return Collections.unmodifiableSet(new LinkedHashSet<>(names));
  }
}
