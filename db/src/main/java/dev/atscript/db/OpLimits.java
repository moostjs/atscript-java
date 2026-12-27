package dev.atscript.db;

import dev.atscript.AtNode;
import dev.atscript.Messages;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The limits ({@code @expect.min} and its kin) of the numbers a patch changes by an operator. The
 * result is known to the database only, so a limit is turned into one of the stored value: {@code
 * {"$inc": n}} keeps a field at or below its maximum for just the rows where it is at or below that
 * maximum less {@code n}.
 */
final class OpLimits {
  private static final Map<String, String> TEXTS =
      Map.of(
          "FIELD_OP_MIN", "The result must be at least {min}",
          "FIELD_OP_MAX", "The result must be at most {max}",
          "FIELD_OP_EXCLUSIVE_MIN", "The result must be greater than {min}",
          "FIELD_OP_EXCLUSIVE_MAX", "The result must be less than {max}");

  /** How a value inside a limit compares with it. */
  private enum Is {
    LESS("$lt"),
    MOST("$lte"),
    MORE("$gt"),
    LEAST("$gte");

    final String operator;

    Is(String operator) {
      this.operator = operator;
    }

    /** With both sides negated. */
    Is mirrored() {
      return switch (this) {
        case LESS -> MORE;
        case MOST -> LEAST;
        case MORE -> LESS;
        case LEAST -> MOST;
      };
    }

    /** What holds where this does not. */
    Is opposite() {
      return switch (this) {
        case LESS -> LEAST;
        case MOST -> MORE;
        case MORE -> MOST;
        case LEAST -> LESS;
      };
    }

    boolean holds(double value, double limit) {
      return switch (this) {
        case LESS -> value < limit;
        case MOST -> value <= limit;
        case MORE -> value > limit;
        case LEAST -> value >= limit;
      };
    }
  }

  private record Limit(Is is, double value) {}

  private record Change(AtColumn column, Values.FieldOp op, List<Limit> limits) {
    double result(double stored) {
      return op.multiply() ? stored * op.operand() : stored + op.operand();
    }

    /**
     * What becomes of a stored value outside of the limits. A result on a limit that is no value itself
     * is that limit: 128.01 - 28.01 is 99.99999999999999, which passes for "less than 100".
     */
    double refused(double stored) {
      double result = result(stored);
      double error = Math.max(Math.abs(stored), Math.abs(result)) * EPSILON * 2;
      for (Limit limit : limits) {
        if ((limit.is == Is.LESS || limit.is == Is.MORE)
            && Math.abs(result - limit.value) <= error) {
          return limit.value;
        }
      }
      return result;
    }

    /** What the stored value has to be, so that the result is inside of a limit. */
    Map.Entry<Is, Object> bound(Limit limit) {
      double by = op.operand();
      Is is = op.multiply() && by < 0 ? limit.is.mirrored() : limit.is;
      // (a tiny factor divides past the largest number, with which no database compares)
      double bound = finite(op.multiply() ? limit.value / by : limit.value - by);
      boolean whole =
          column.type().metadata().containsKey("expect.int")
              || !op.multiply() && isWhole(limit.value) && isWhole(by);
      if (whole) {
        // (the next one inside: a column of whole numbers compares with those only)
        bound = is == Is.MOST || is == Is.MORE ? Math.floor(bound) : Math.ceil(bound);
      } else if (is == Is.MOST || is == Is.LEAST) {
        // (a stored 0.1 may take 0.9 more up to 1, but 1 - 0.9 is 0.09999999999999998)
        double error = Math.abs(op.multiply() ? bound : limit.value) * EPSILON;
        bound = finite(is == Is.MOST ? bound + error : bound - error);
      }
      return Map.entry(is, Numbers.number(bound + 0.0));
    }
  }

  private static final double EPSILON = Math.ulp(1.0);

  private final AtTable table;
  private final List<Change> changes;
  private final Map<String, Object> within;
  private final Map<String, Object> beyond;

  private OpLimits(AtTable table, List<Change> changes) {
    this.table = table;
    this.changes = changes;
    List<Object> within = new ArrayList<>();
    List<Object> beyond = new ArrayList<>();
    for (Change change : changes) {
      String path = change.column.path();
      List<Object> inside = new ArrayList<>();
      for (Limit limit : change.limits) {
        Map.Entry<Is, Object> bound = change.bound(limit);
        inside.add(Map.of(path, Map.of(bound.getKey().operator, bound.getValue())));
        beyond.add(Map.of(path, Map.of(bound.getKey().opposite().operator, bound.getValue())));
      }
      // (an empty field counts as 0)
      Map<String, Object> empty = new LinkedHashMap<>();
      empty.put(path, null);
      double result = change.result(0);
      if (change.limits.stream().allMatch(limit -> limit.is.holds(result, limit.value))) {
        within.add(Map.of("$or", List.of(Map.of("$and", inside), empty)));
      } else {
        within.addAll(inside);
        beyond.add(empty);
      }
    }
    this.within = Map.of("$and", within);
    this.beyond = Map.of("$or", beyond);
  }

  /** Those of a patch, without what the server adds to it; null when no such field has a limit. */
  static OpLimits of(AtTable table, RowPatch patch) {
    List<Change> changes = new ArrayList<>();
    patch.ops.forEach(
        (path, op) -> {
          AtColumn column = table.columns().get(path);
          List<Limit> limits = column == null ? List.of() : limits(column.type(), op);
          if (!limits.isEmpty()) {
            changes.add(new Change(column, op, limits));
          }
        });
    return changes.isEmpty() ? null : new OpLimits(table, changes);
  }

  /** ({@code {"$mul": 0}} stores 0 in every row: that was checked with the patch) */
  private static List<Limit> limits(AtNode type, Values.FieldOp op) {
    if (op.multiply() && op.operand() == 0) {
      return List.of();
    }
    List<Limit> out = new ArrayList<>();
    limit(type, "expect.min", "minValue", Is.LEAST, out);
    limit(type, "expect.max", "maxValue", Is.MOST, out);
    limit(type, "expect.exclusiveMin", "exclusiveMinValue", Is.MORE, out);
    limit(type, "expect.exclusiveMax", "exclusiveMaxValue", Is.LESS, out);
    return out;
  }

  private static void limit(AtNode type, String name, String field, Is is, List<Limit> out) {
    Object given = type.metadata().get(name);
    if ((given instanceof Map<?, ?> map ? map.get(field) : given) instanceof Number limit) {
      out.add(new Limit(is, limit.doubleValue()));
    }
  }

  private static boolean isWhole(double value) {
    return value == Math.rint(value);
  }

  private static double finite(double value) {
    return Math.min(Math.max(value, -Double.MAX_VALUE), Double.MAX_VALUE);
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /** Those rows of a filter whose results are all inside of the limits. */
  Map<String, Object> within(Map<String, Object> filter) {
    return Map.of("$and", List.of(filter, within));
  }

  /** The other rows of a filter. */
  Map<String, Object> beyond(Map<String, Object> filter) {
    return Map.of("$and", List.of(filter, beyond));
  }

  /** Whether there is a row for a filter, as it is now. */
  boolean any(RowStore store, Map<String, Object> filter) {
    return !find(store, filter).isEmpty();
  }

  private List<Object[]> find(RowStore store, Map<String, Object> filter) {
    return store.find(changes.stream().map(Change::column).toList(), filter, true, true);
  }

  /**
   * Refuses a write that leaves the limits in the row of a filter. The error names the limit and not
   * the result, which would tell the stored number to somebody who may write the field and not read
   * it.
   *
   * @return false when there is no such row, true when it is inside of the limits by now
   */
  boolean refuse(RowStore store, Map<String, Object> filter) {
    List<Object[]> found = find(store, filter);
    if (found.isEmpty()) {
      return false;
    }
    Map<String, List<ValidationError>> refused = new HashMap<>();
    for (int i = 0; i < changes.size(); i++) {
      Change change = changes.get(i);
      Object stored = store.value(change.column, found.get(0)[i]);
      double result = change.refused(stored instanceof Number n ? n.doubleValue() : 0);
      for (ValidationError error :
          change.column.type().validator().validate(Numbers.number(result))) {
        String code = "FIELD_OP_" + error.code();
        Map<String, Object> params = new LinkedHashMap<>(error.params());
        params.remove("actual");
        refused
            .computeIfAbsent(change.column.path(), path -> new ArrayList<>())
            .add(
                error
                    .at(change.column.path())
                    .told(code, Messages.format(TEXTS.get(code), params), params));
      }
    }
    if (refused.isEmpty()) {
      return true;
    }
    // (in the order of the model, as those of plain values)
    throw new ValidationException(
        table.columns().keySet().stream()
            .filter(refused::containsKey)
            .flatMap(path -> refused.get(path).stream())
            .toList());
  }

  // ── What clients send ─────────────────────────────────────────────────────

  /**
   * The fields with a limit that patches change by an operator, those of rows inside of them by their
   * path from here: {@code lines.qty}. Whether such a patch is refused tells something of the stored
   * number. The patches need not be valid.
   */
  static Set<String> named(AtTable table, List<?> patches) {
    Set<String> out = new LinkedHashSet<>();
    named(table, patches, "", out);
    return out;
  }

  private static void named(AtTable table, List<?> patches, String prefix, Set<String> out) {
    for (Object raw : patches) {
      if (!(raw instanceof Map)) {
        continue;
      }
      Map<String, Object> patch = Values.object(raw);
      fields(table, patch, "", prefix, out);
      for (AtTable.Relation relation : table.relations()) {
        List<Object> rows = new ArrayList<>();
        if (patch.get(relation.name()) instanceof List<?> list) {
          rows.addAll(list);
        } else if (patch.get(relation.name()) instanceof Map<?, ?> map) {
          // (one row, or operators with lists of them)
          rows.add(map);
          map.values().stream()
              .filter(List.class::isInstance)
              .forEach(list -> rows.addAll((List<?>) list));
        }
        if (!rows.isEmpty()) {
          AtTable target = table.related(relation);
          if (!target.view()) {
            named(target, rows, prefix + relation.name() + ".", out);
          }
        }
      }
    }
  }

  private static void fields(
      AtTable table, Map<String, Object> patch, String around, String prefix, Set<String> out) {
    patch.forEach(
        (name, value) -> {
          String path = around + name;
          Values.FieldOp op = Values.fieldOp(value);
          if (op != null) {
            AtColumn column = table.columns().get(path);
            if (column != null && !limits(column.type(), op).isEmpty()) {
              out.add(prefix + path);
            }
          } else if (value instanceof Map && table.writes().merge.contains(path)) {
            fields(table, Values.object(value), path + ".", prefix, out);
          }
        });
  }

  /** Whether a field, also one of related rows, is one that nobody gets to read. */
  static boolean writeOnly(AtTable table, String path) {
    int dot = path.indexOf('.');
    AtTable.Relation relation = dot < 0 ? null : table.relationNamed(path.substring(0, dot));
    if (relation != null) {
      return writeOnly(table.related(relation), path.substring(dot + 1));
    }
    return TypeShape.writeOnly(table.type()).contains(path);
  }
}
