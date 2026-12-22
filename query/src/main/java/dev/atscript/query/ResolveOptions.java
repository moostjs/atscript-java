package dev.atscript.query;

import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;

/** What the caller of {@link Aggregates#resolveBuckets} knows about the table. Immutable. */
public final class ResolveOptions {
  public static final ResolveOptions DEFAULT = new ResolveOptions(null, null, null, null);

  final Boolean aggregate;
  final Predicate<String> isField;
  final List<String> fns;
  final Function<String, Boolean> isNumericField;

  private ResolveOptions(
      Boolean aggregate,
      Predicate<String> isField,
      List<String> fns,
      Function<String, Boolean> isNumericField) {
    this.aggregate = aggregate;
    this.isField = isField;
    this.fns = fns;
    this.isNumericField = isNumericField;
  }

  /** Whether the query is an aggregate query. By default: when {@code $groupBy} is not empty. */
  public ResolveOptions aggregate(boolean aggregate) {
    return new ResolveOptions(aggregate, isField, fns, isNumericField);
  }

  /**
   * Whether a name is a field of the table, which the alias of a bucket or an expression must not
   * be. By default the plain fields of {@code $select} are.
   */
  public ResolveOptions isField(Predicate<String> isField) {
    return new ResolveOptions(aggregate, isField, fns, isNumericField);
  }

  /** The aggregate functions allowed. By default any name is. */
  public ResolveOptions fns(List<String> fns) {
    return new ResolveOptions(aggregate, isField, List.copyOf(fns), isNumericField);
  }

  /**
   * Whether a field of the table holds numbers; null when unknown, and for a field the request may
   * not see: the answer shows in the issues. Read by {@link Aggregates#resolveNested} only.
   */
  public ResolveOptions isNumericField(Function<String, Boolean> isNumericField) {
    return new ResolveOptions(aggregate, isField, fns, isNumericField);
  }
}
