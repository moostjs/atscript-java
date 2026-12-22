package dev.atscript;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** What {@link AtSerializer} writes of a type. Immutable. */
public final class SerializeOptions {
  /** Rewrites one annotation of a payload. */
  @FunctionalInterface
  public interface AnnotationFilter {
    /** The entry to write, or null to leave the annotation out. */
    Map.Entry<String, Object> apply(String key, Object value, AtNode owner);
  }

  public static final SerializeOptions DEFAULT = new SerializeOptions(0, Set.of(), null, null);

  final double refDepth;
  final Set<String> ignore;
  final AnnotationFilter filter;
  final Function<AtNode, Map<String, Object>> overrides;

  private SerializeOptions(
      double refDepth,
      Set<String> ignore,
      AnnotationFilter filter,
      Function<AtNode, Map<String, Object>> overrides) {
    this.refDepth = refDepth;
    this.ignore = ignore;
    this.filter = filter;
    this.overrides = overrides;
  }

  /**
   * How many levels of references to other types to write: 0 leaves them out, a half step ({@code
   * 0.5}) writes the last level as id and metadata only.
   */
  public SerializeOptions refDepth(double refDepth) {
    return new SerializeOptions(refDepth, ignore, filter, overrides);
  }

  /** Leaves these annotations out. */
  public SerializeOptions ignore(Set<String> annotations) {
    return new SerializeOptions(refDepth, Set.copyOf(annotations), filter, overrides);
  }

  public SerializeOptions filter(AnnotationFilter filter) {
    return new SerializeOptions(refDepth, ignore, filter, overrides);
  }

  /** Annotations to write over a type's own; {@link Undefined#INSTANCE} removes one. */
  public SerializeOptions overrides(Function<AtNode, Map<String, Object>> overrides) {
    return new SerializeOptions(refDepth, ignore, filter, overrides);
  }
}
