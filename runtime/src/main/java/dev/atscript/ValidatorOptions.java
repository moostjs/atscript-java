package dev.atscript;

import java.util.List;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;

/** How a {@link Validator} treats missing and unknown properties. Immutable. */
public final class ValidatorOptions {
  /** What happens to a property the type does not declare. */
  public enum UnknownProps {
    /** Report it. */
    ERROR,
    /** Remove it from the value, once the whole value has passed. */
    STRIP,
    IGNORE
  }

  /** Which required properties may be missing. */
  public enum Partial {
    NONE,
    /** Those of the outermost object. */
    TOP,
    /** Those of every object. */
    DEEP
  }

  public static final ValidatorOptions DEFAULT =
      new ValidatorOptions(Partial.NONE, null, null, 10, List.of(), null, Set.of(), false);

  final Partial partial;
  final BiPredicate<AtNode, String> partialIf;
  /** Null where it was not said: then it is {@link UnknownProps#ERROR}. */
  final UnknownProps unknownProps;
  final int errorLimit;
  final List<ValidatorPlugin> plugins;
  final BiFunction<AtNode, String, AtNode> replace;
  final Set<String> skip;
  final boolean checkOnly;

  private ValidatorOptions(
      Partial partial,
      BiPredicate<AtNode, String> partialIf,
      UnknownProps unknownProps,
      int errorLimit,
      List<ValidatorPlugin> plugins,
      BiFunction<AtNode, String, AtNode> replace,
      Set<String> skip,
      boolean checkOnly) {
    this.partial = partial;
    this.partialIf = partialIf;
    this.unknownProps = unknownProps;
    this.errorLimit = errorLimit;
    this.plugins = plugins;
    this.replace = replace;
    this.skip = skip;
    this.checkOnly = checkOnly;
  }

  public ValidatorOptions partial(Partial partial) {
    return new ValidatorOptions(
        partial, null, unknownProps, errorLimit, plugins, replace, skip, checkOnly);
  }

  /** Lets the required properties of each object, by type and path, be missing. */
  public ValidatorOptions partialIf(BiPredicate<AtNode, String> partialIf) {
    return new ValidatorOptions(
        Partial.NONE, partialIf, unknownProps, errorLimit, plugins, replace, skip, checkOnly);
  }

  public ValidatorOptions unknownProps(UnknownProps unknownProps) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip, checkOnly);
  }

  /** How many errors to collect before giving up. */
  public ValidatorOptions errorLimit(int errorLimit) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip, checkOnly);
  }

  public ValidatorOptions plugins(ValidatorPlugin... plugins) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, List.of(plugins), replace, skip, checkOnly);
  }

  /** Validates against another type where the function, by type and path, gives one. */
  public ValidatorOptions replace(BiFunction<AtNode, String, AtNode> replace) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip, checkOnly);
  }

  /** Leaves out the properties at these paths. */
  public ValidatorOptions skip(Set<String> paths) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, Set.copyOf(paths), checkOnly);
  }

  /**
   * Only checks and never changes the value: what {@link UnknownProps#STRIP} would remove passes and
   * stays. {@link #unknownProps}, when it is given too, then wins over {@code @expect.unknownProps} in
   * the model.
   */
  public ValidatorOptions checkOnly() {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip, true);
  }
}
