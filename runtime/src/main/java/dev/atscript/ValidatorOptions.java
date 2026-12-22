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
      new ValidatorOptions(Partial.NONE, null, UnknownProps.ERROR, 10, List.of(), null, Set.of());

  final Partial partial;
  final BiPredicate<AtNode, String> partialIf;
  final UnknownProps unknownProps;
  final int errorLimit;
  final List<ValidatorPlugin> plugins;
  final BiFunction<AtNode, String, AtNode> replace;
  final Set<String> skip;

  private ValidatorOptions(
      Partial partial,
      BiPredicate<AtNode, String> partialIf,
      UnknownProps unknownProps,
      int errorLimit,
      List<ValidatorPlugin> plugins,
      BiFunction<AtNode, String, AtNode> replace,
      Set<String> skip) {
    this.partial = partial;
    this.partialIf = partialIf;
    this.unknownProps = unknownProps;
    this.errorLimit = errorLimit;
    this.plugins = plugins;
    this.replace = replace;
    this.skip = skip;
  }

  public ValidatorOptions partial(Partial partial) {
    return new ValidatorOptions(partial, null, unknownProps, errorLimit, plugins, replace, skip);
  }

  /** Lets the required properties of each object, by type and path, be missing. */
  public ValidatorOptions partialIf(BiPredicate<AtNode, String> partialIf) {
    return new ValidatorOptions(
        Partial.NONE, partialIf, unknownProps, errorLimit, plugins, replace, skip);
  }

  public ValidatorOptions unknownProps(UnknownProps unknownProps) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip);
  }

  /** How many errors to collect before giving up. */
  public ValidatorOptions errorLimit(int errorLimit) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip);
  }

  public ValidatorOptions plugins(ValidatorPlugin... plugins) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, List.of(plugins), replace, skip);
  }

  /** Validates against another type where the function, by type and path, gives one. */
  public ValidatorOptions replace(BiFunction<AtNode, String, AtNode> replace) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, skip);
  }

  /** Leaves out the properties at these paths. */
  public ValidatorOptions skip(Set<String> paths) {
    return new ValidatorOptions(
        partial, partialIf, unknownProps, errorLimit, plugins, replace, Set.copyOf(paths));
  }
}
