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
  private final WriteChecks checks;
  private final ValidatorOptions options;

  PatchNormalizer(WriteChecks checks, ValidatorOptions options) {
    this.checks = checks;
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
    boolean rows =
        type.metadata().containsKey("db.rel.from") || type.metadata().containsKey("db.rel.via");
    boolean json = !rows && type.metadata().containsKey("db.json");
    if (type.type().kind() == Kind.ARRAY && !json && WriteChecks.arrayOps(value)) {
      AtNode of = type.type().of();
      Map<String, Object> ops = Values.object(value);
      ops.replaceAll(
          (op, items) ->
              op.equals("$replace") || op.equals("$insert") || op.equals("$upsert") && !rows
                  ? normalize(type, items, path)
                  : items instanceof List<?> list
                      ? list.stream().map(item -> item(of, item, path, rows)).toList()
                      : items);
      return ops;
    }
    if (type.type().kind() == Kind.OBJECT && !json && !rows && value instanceof Map) {
      row(type, Values.object(value), path);
      return value;
    }
    return normalize(type, value, path);
  }

  /** An item of a relation is a patch of a row. */
  private Object item(AtNode type, Object value, String path, boolean row) {
    if (row && type.type().kind() == Kind.OBJECT && value instanceof Map) {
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
            (def, at) -> checks.partial(at.isEmpty() ? path : path + "." + at)));
  }
}
