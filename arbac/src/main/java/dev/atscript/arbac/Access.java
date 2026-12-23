package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Function;

/**
 * What a role may do with a table. The scope of all of it applies to each part; a part can have a
 * scope of its own, which can only narrow the rows, and names other fields where it names any:
 *
 * <pre>{@code
 * Access.<Staff>to("tickets")
 *     .scope(staff -> Scope.where(Map.of("teamId", staff.teamId())).without("cost"))
 *     .read()
 *     .write(staff -> Scope.ALL.writes("title", "status"), Access.Op.UPDATE)
 *     .actions("close")
 * }</pre>
 */
public final class Access<A> {
  /** What there is to do with a table. */
  public enum Op {
    READ("query", "pages", "getOne", "getOneComposite", "geo", "meta", "metaForm"),
    /** Only what forms need to know: for someone who may write, not read. */
    META("meta", "metaForm"),
    INSERT("insert"),
    UPDATE("update"),
    REPLACE("replace"),
    REMOVE("remove", "removeComposite");

    final List<String> actions;

    Op(String... actions) {
      this.actions = List.of(actions);
    }
  }

  private static final Op[] WRITES = {Op.INSERT, Op.UPDATE, Op.REPLACE, Op.REMOVE};

  private record Part<A>(List<String> actions, Rule.Scoping<A> scope) {}

  private final String resource;
  private final Rule.Scoping<A> scope;
  private final List<Part<A>> parts;

  private Access(String resource, Rule.Scoping<A> scope, List<Part<A>> parts) {
    this.resource = resource;
    this.scope = scope;
    this.parts = parts;
  }

  /** Nothing yet, of the table with this resource name. */
  public static <A> Access<A> to(String resource) {
    return new Access<>(resource, null, List.of());
  }

  /** How far all of it goes; null for a user it is not for. */
  public Access<A> scope(Function<A, Scope> scope) {
    return scope((user, id) -> scope.apply(user));
  }

  public Access<A> scope(Rule.Scoping<A> scope) {
    if (this.scope != null) {
      throw new IllegalStateException("There is a scope already");
    }
    return new Access<>(resource, scope, parts);
  }

  public Access<A> read() {
    return with(actions(Op.READ), null);
  }

  public Access<A> read(Function<A, Scope> scope) {
    return with(actions(Op.READ), (user, id) -> scope.apply(user));
  }

  /** Inserting, changing, replacing and removing rows, or only the ones named. */
  public Access<A> write(Op... ops) {
    return with(actions(ops.length == 0 ? WRITES : ops), null);
  }

  public Access<A> write(Function<A, Scope> scope, Op... ops) {
    return with(actions(ops.length == 0 ? WRITES : ops), (user, id) -> scope.apply(user));
  }

  /** The actions of the table itself, by name. */
  public Access<A> actions(String... names) {
    return with(List.of(names), null);
  }

  public Access<A> actions(Function<A, Scope> scope, String... names) {
    return with(List.of(names), (user, id) -> scope.apply(user));
  }

  private static List<String> actions(Op... ops) {
    return Arrays.stream(ops).flatMap(op -> op.actions.stream()).distinct().toList();
  }

  /** (what an earlier part allows, a later one does not allow again) */
  private Access<A> with(List<String> actions, Rule.Scoping<A> scope) {
    List<Part<A>> out = new ArrayList<>(parts);
    out.add(
        new Part<>(
            actions.stream()
                .filter(action -> parts.stream().noneMatch(one -> one.actions.contains(action)))
                .toList(),
            scope));
    return new Access<>(resource, this.scope, List.copyOf(out));
  }

  List<Rule<A>> rules() {
    List<Rule<A>> out = new ArrayList<>();
    for (Part<A> part : parts) {
      Rule.Scoping<A> scope = over(this.scope, part.scope);
      part.actions.forEach(action -> out.add(new Rule<>(resource, action, scope)));
    }
    return out;
  }

  private static <A> Rule.Scoping<A> over(Rule.Scoping<A> shared, Rule.Scoping<A> own) {
    if (shared == null) {
      return own == null ? Rule.unlimited() : own;
    }
    if (own == null) {
      return shared;
    }
    return (user, id) -> {
      Scope all = shared.of(user, id);
      Scope part = all == null ? null : own.of(user, id);
      return part == null ? null : part.over(all);
    };
  }
}
