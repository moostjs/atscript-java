package dev.atscript;

import dev.atscript.ValidatorOptions.UnknownProps;
import dev.atscript.internal.JsRegex;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The constraints of a node's metadata, read once. */
final class Checks {
  static final Checks NONE = new Checks(Map.of());

  /** A limit and the app's message for it. */
  record Bound(Number limit, double value, String message) {}

  record PatternCheck(JsRegex regex, String pattern, String flags, String message, String code) {}

  final boolean empty;
  final boolean required;
  final String requiredMessage;
  final Bound minLength;
  final Bound maxLength;
  final PatternCheck[] patterns;
  final boolean integer;
  final String integerMessage;
  final Bound min;
  final Bound max;
  final Bound exclusiveMin;
  final Bound exclusiveMax;
  final boolean uniqueItems;
  final String uniqueItemsMessage;
  final Bound minKeys;
  final Bound maxKeys;
  /** What an object does with keys its type does not have, or null: as the options say. */
  final UnknownProps unknownProps;
  final boolean arrayKey;
  final String expectMessage;

  private Checks(Map<String, Object> m) {
    required = truthy(m.get("meta.required"));
    requiredMessage = message(m.get("meta.required"));
    minLength = bound(m.get("expect.minLength"), "length");
    maxLength = bound(m.get("expect.maxLength"), "length");
    patterns = patterns(m.get("expect.pattern"));
    integer = truthy(m.get("expect.int"));
    integerMessage = message(m.get("expect.int"));
    min = bound(m.get("expect.min"), "minValue");
    max = bound(m.get("expect.max"), "maxValue");
    exclusiveMin = bound(m.get("expect.exclusiveMin"), "exclusiveMinValue");
    exclusiveMax = bound(m.get("expect.exclusiveMax"), "exclusiveMaxValue");
    uniqueItems = truthy(m.get("expect.array.uniqueItems"));
    uniqueItemsMessage = message(m.get("expect.array.uniqueItems"));
    minKeys = bound(m.get("expect.minKeys"), "count");
    maxKeys = bound(m.get("expect.maxKeys"), "count");
    unknownProps =
        m.get("expect.unknownProps") instanceof String own
            ? UnknownProps.valueOf(own.toUpperCase(Locale.ROOT))
            : null;
    arrayKey = truthy(m.get("expect.array.key"));
    expectMessage = m.get("expect.message") instanceof String s && !s.isEmpty() ? s : null;
    empty =
        !required
            && minLength == null
            && maxLength == null
            && patterns.length == 0
            && !integer
            && min == null
            && max == null
            && exclusiveMin == null
            && exclusiveMax == null
            && !uniqueItems
            && minKeys == null
            && maxKeys == null;
  }

  static Checks of(Map<String, Object> metadata) {
    return metadata.isEmpty() ? NONE : new Checks(metadata);
  }

  /** What becomes of the unknown keys of an object: what its type or field says goes before the options. */
  static UnknownProps unknownProps(AtNode node, ValidatorOptions options) {
    UnknownProps own = node.checks().unknownProps;
    UnknownProps given = options.unknownProps;
    if (own != null && (given == null || !options.checkOnly)) {
      return own;
    }
    return given == null ? UnknownProps.ERROR : given;
  }

  static boolean truthy(Object value) {
    return value != null
        && !Boolean.FALSE.equals(value)
        && !"".equals(value)
        && !(value instanceof Number n && (n.doubleValue() == 0 || n.doubleValue() != n.doubleValue()));
  }

  private static String message(Object annotation) {
    return annotation instanceof Map<?, ?> m && m.get("message") instanceof String s && !s.isEmpty()
        ? s
        : null;
  }

  private static Bound bound(Object annotation, String field) {
    Object limit = annotation instanceof Map<?, ?> m ? m.get(field) : annotation;
    return limit instanceof Number n ? new Bound(n, n.doubleValue(), message(annotation)) : null;
  }

  private static PatternCheck[] patterns(Object annotation) {
    if (!(annotation instanceof List<?> list)) {
      return new PatternCheck[0];
    }
    return list.stream()
        .map(item -> (Map<?, ?>) item)
        .filter(item -> truthy(item.get("pattern")))
        .map(
            item -> {
              String pattern = (String) item.get("pattern");
              String flags = truthy(item.get("flags")) ? (String) item.get("flags") : null;
              String message = message(item);
              return new PatternCheck(
                  JsRegex.of(pattern, flags), pattern, flags, message, Messages.formatCode(message));
            })
        .toArray(PatternCheck[]::new);
  }
}
