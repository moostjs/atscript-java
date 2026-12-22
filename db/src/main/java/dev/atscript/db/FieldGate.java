package dev.atscript.db;

import dev.atscript.query.Filters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Checks each field a request names against what the table allows in that place. {@code /meta} is made
 * from the same facts, so a client that follows it is never refused.
 */
final class FieldGate {
  /** The places a field can be named in: its name for programs, and in sentences. */
  private enum Place {
    FILTER("filter", "Filtering on", "filter"),
    SORT("sort", "Sorting on", "sort by"),
    SELECT("select", "Selecting", "select");

    final String code;
    final String doing;
    final String verb;

    Place(String code, String doing, String verb) {
      this.code = code;
      this.doing = doing;
      this.verb = verb;
    }
  }

  private static final int SHOWN_LEAVES = 5;

  private final AtTable table;
  private final boolean manualFilters;

  FieldGate(AtTable table) {
    this.table = table;
    this.manualFilters = "manual".equals(table.type().meta("db.table.filterable"));
  }

  void select(String path, ReadRules rules) {
    check(path, Place.SELECT, null, rules);
  }

  void sort(String path, ReadRules rules) {
    check(path, Place.SORT, null, rules);
  }

  /** Every field of a filter, in the order the client wrote them. */
  void filter(Map<?, ?> filter, ReadRules rules) {
    String unknown = unknownLogic(filter);
    if (unknown != null) {
      throw RequestException.invalidQuery(
          unknown, "Unsupported filter operator \"" + unknown + "\" — use $and, $or or $not");
    }
    eachField(filter, (path, value) -> check(path, Place.FILTER, value, rules));
  }

  interface EntryVisitor {
    void entry(String path, Object value);
  }

  /** Calls {@code visit} for each {@code {path: value}} of a filter, through its logic. */
  static void eachField(Object filter, EntryVisitor visit) {
    if (!(filter instanceof Map<?, ?> node)) {
      return;
    }
    for (Map.Entry<?, ?> entry : node.entrySet()) {
      String key = (String) entry.getKey();
      if (key.equals("$not")) {
        eachField(entry.getValue(), visit);
      } else if (Filters.isLogicalKey(key)) {
        if (entry.getValue() instanceof List<?> children) {
          children.forEach(child -> eachField(child, visit));
        }
      } else {
        visit.entry(key, entry.getValue());
      }
    }
  }

  private static String unknownLogic(Map<?, ?> filter) {
    String[] found = new String[1];
    eachField(
        filter,
        (key, value) -> {
          if (found[0] == null && key.startsWith("$")) {
            found[0] = key;
          }
        });
    return found[0];
  }

  // ── One field ─────────────────────────────────────────────────────────────

  private void check(String path, Place place, Object value, ReadRules rules) {
    if (!exists(path, rules)) {
      throw RequestException.unknownField(path);
    }
    if (place == Place.FILTER && Filters.hasRelationOp(value)) {
      relation(path);
    }
    AtColumn column = table.columns().get(path);
    if (column != null) {
      if (place != Place.SELECT) {
        column(column, place, value);
      }
      return;
    }
    if (table.relation(path) != null) {
      throw refused(path, place, "NAVIGATION_PATH", navigation(path, place), null);
    }
    if (table.objects().containsKey(path)) {
      object(path, place, value, rules);
      return;
    }
    AtColumn around = table.columnAround(path);
    if (around == null) {
      throw RequestException.unknownField(path);
    }
    if (around.encrypted()) {
      throw refused(
          path,
          place,
          "FIELD_ENCRYPTED",
          place == Place.SELECT
              ? "\"" + path + "\" is inside encrypted field \"" + around.path()
                  + "\" — select the encrypted parent \"" + around.path() + "\" instead."
              : "Cannot " + place.verb + " encrypted field \"" + path + "\"",
          null);
    }
    throw refused(
        path,
        place,
        "FIELD_IN_JSON",
        "\"" + path + "\" is inside JSON-stored column \"" + around.path()
            + "\" — this adapter cannot " + place.verb + " JSON paths; select \"" + around.path()
            + "\" and read the value client-side.",
        around.path());
  }

  private boolean exists(String path, ReadRules rules) {
    return table.exists(path) && table.visible(path, rules);
  }

  private void column(AtColumn column, Place place, Object value) {
    String reason =
        place == Place.SORT ? sortProblem(column) : filterProblem(column, onlyExists(value));
    if (reason != null) {
      throw refused(
          column.path(),
          place,
          column.writeOnly()
              ? "FIELD_WRITE_ONLY"
              : column.encrypted() ? "FIELD_ENCRYPTED" : "FIELD_NOT_PERMITTED",
          place.doing + " field \"" + column.path() + "\" is not permitted — " + reason,
          null);
    }
  }

  private String sortProblem(AtColumn column) {
    if (column.sortable()) {
      return null;
    }
    return sealedProblem(column) != null
        ? sealedProblem(column)
        : column.comparable()
            ? "add @db.column.sortable to enable."
            : "adapter cannot sort on this storage type.";
  }

  private String filterProblem(AtColumn column, boolean onlyExists) {
    if (column.filterable() || onlyExists && !column.filterOps().isEmpty()) {
      return null;
    }
    if (sealedProblem(column) != null) {
      return sealedProblem(column);
    }
    if (column.storage() != AtColumn.Storage.JSON || onlyExists && manualFilters) {
      return "add @db.column.filterable to enable.";
    }
    return "adapter cannot filter on this storage type"
        + (column.filterOps().isEmpty()
            ? "."
            : " (accepted operators: " + String.join(", ", column.filterOps()) + ").");
  }

  private static String sealedProblem(AtColumn column) {
    return column.writeOnly()
        ? "field is @db.writeOnly."
        : column.encrypted()
            ? "field is @db.encrypted (ciphertext cannot be compared or ordered)."
            : null;
  }

  private static boolean onlyExists(Object value) {
    return value instanceof Map<?, ?> ops && ops.size() == 1 && ops.containsKey("$exists");
  }

  /** An object kept as columns can be selected, and tested for null through its columns. */
  private void object(String path, Place place, Object value, ReadRules rules) {
    if (place == Place.SELECT) {
      return;
    }
    List<AtColumn> leaves = table.below(path);
    List<String> visible =
        leaves.stream().map(AtColumn::path).filter(leaf -> exists(leaf, rules)).toList();
    if (visible.isEmpty() && !leaves.isEmpty()) {
      throw RequestException.unknownField(path);
    }
    if (place == Place.FILTER
        && isNullTest(value)
        && !leaves.isEmpty()
        && visible.size() == leaves.size()
        && leaves.stream().allMatch(leaf -> filterProblem(leaf, true) == null)) {
      return;
    }
    String shown = String.join(", ", visible.subList(0, Math.min(SHOWN_LEAVES, visible.size())));
    throw refused(
        path,
        place,
        "FIELD_NESTED_OBJECT",
        "\"" + path + "\" is a nested object — filter or sort on one of its leaves ("
            + (leaves.isEmpty() ? "no leaf fields" : shown)
            + (visible.size() > SHOWN_LEAVES ? ", …)" : ")"),
        null);
  }

  /** Whether a condition only asks if there is a value. */
  static boolean isNullTest(Object value) {
    return value == null
        || value instanceof Map<?, ?> ops
            && !ops.isEmpty()
            && ops.entrySet().stream()
                .allMatch(
                    op ->
                        "$exists".equals(op.getKey())
                            ? op.getValue() instanceof Boolean
                            : ("$eq".equals(op.getKey()) || "$ne".equals(op.getKey()))
                                && op.getValue() == null);
  }

  private void relation(String path) {
    if (table.relation(path) == null || !table.relation(path).name().equals(path)) {
      throw RequestException.badRequest(
          path,
          "\"" + path + "\" is not a relation",
          "NOT_A_RELATION",
          Map.of("field", path));
    }
    throw RequestException.badRequest(
        path, "Filtering by related rows is not supported", "NOT_SUPPORTED", null);
  }

  private String navigation(String path, Place place) {
    String name = table.relation(path).name();
    if (name.equals(path)) {
      return "\"" + path + "\" is a navigation property — related rows are not served here";
    }
    return "\"" + path + "\" is a navigation path — cannot " + place.verb + " related rows";
  }

  private static RequestException refused(
      String path, Place place, String code, String message, String column) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("field", path);
    params.put("op", place.code);
    if (column != null) {
      params.put("column", column);
    }
    return RequestException.badRequest(path, message, code, params);
  }
}
