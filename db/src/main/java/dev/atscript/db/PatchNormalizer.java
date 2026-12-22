package dev.atscript.db;

import dev.atscript.AtDef.Kind;
import dev.atscript.AtDef.PropPattern;
import dev.atscript.AtNode;
import dev.atscript.Normalizer;
import dev.atscript.ValidatorOptions;
import java.util.List;
import java.util.Map;

/** Applies {@code @normalize.*} to a patch: to the values it sets, also those inside operators. */
final class PatchNormalizer {
  private final WriteLayout layout;
  private final ValidatorOptions options;

  PatchNormalizer(WriteLayout layout, ValidatorOptions options) {
    this.layout = layout;
    this.options = options;
  }

  /** A row that is written whole. */
  Object whole(AtNode type, Map<String, Object> row) {
    return Normalizer.normalize(type, row, options);
  }

  /** Changes a patch in place. */
  void row(AtNode type, Map<String, Object> row, String path) {
    row.replaceAll(
        (key, value) -> {
          AtNode prop = type.prop(key);
          String name = key;
          if (prop == null) {
            for (PropPattern pattern : type.type().propPatterns()) {
              if (prop == null && pattern.matches(key)) {
                prop = pattern.node();
                name = "/" + pattern.source() + "/";
              }
            }
          }
          return prop == null || !Normalizer.hasNormalizers(prop)
              ? value
              : value(prop, value, path.isEmpty() ? name : path + "." + name);
        });
  }

  private Object value(AtNode type, Object value, String path) {
    if (value == null || Values.fieldOp(value) != null) {
      return value;
    }
    boolean json = type.metadata().containsKey("db.json");
    if (type.type().kind() == Kind.ARRAY && !json && WriteChecks.arrayOps(value)) {
      AtNode of = type.type().of();
      Map<String, Object> ops = Values.object(value);
      ops.replaceAll(
          (op, items) ->
              op.equals("$replace") || op.equals("$insert") || op.equals("$upsert")
                  ? normalize(type, items, path)
                  : items instanceof List<?> list
                      ? list.stream().map(item -> normalize(of, item, path)).toList()
                      : items);
      return ops;
    }
    if (type.type().kind() == Kind.OBJECT && !json && value instanceof Map) {
      row(type, Values.object(value), path);
      return value;
    }
    return normalize(type, value, path);
  }

  /** The value is seen from inside the row: paths of the options are those of the row. */
  private Object normalize(AtNode type, Object value, String path) {
    return Normalizer.normalize(
        type,
        value,
        options.partialIf(
            (def, at) -> layout.merge.contains(at.isEmpty() ? path : path + "." + at)));
  }
}
