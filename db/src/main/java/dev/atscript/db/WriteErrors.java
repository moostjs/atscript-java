package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Answers a write that breaks a key with the fields of that key. */
final class WriteErrors {
  /** {@code message}: the app's own, or null. */
  private record Unique(String index, List<String> fields, String message) {
    Unique(String index, List<String> fields) {
      this(index, fields, null);
    }

    static Unique of(WriteLayout.Unique unique) {
      return new Unique(unique.name(), unique.fields(), unique.message());
    }
  }

  private final AtTable table;
  private final WriteLayout layout;
  private final Map<String, String> paths = new LinkedHashMap<>();

  WriteErrors(AtTable table) {
    this.table = table;
    this.layout = table.writes();
    table.columns().values().forEach(column -> paths.put(column.name(), column.path()));
  }

  <T> T writing(Supplier<T> work) {
    try {
      return work.get();
    } catch (ConstraintViolation e) {
      throw switch (e.kind()) {
        case UNIQUE -> RequestException.conflict("CONFLICT", unique(e));
        case MISSING_TARGET -> foreignKey(missing(e));
        case STILL_REFERENCED -> foreignKey(List.of(referenced(e, "update")));
      };
    }
  }

  <T> T removing(Supplier<T> work) {
    try {
      return work.get();
    } catch (ConstraintViolation e) {
      throw RequestException.conflict("CONFLICT", List.of(referenced(e, "delete from")));
    }
  }

  private static RequestException foreignKey(List<Map<String, Object>> entries) {
    return RequestException.of(
        400, "Bad Request", (String) entries.get(0).get("message"), "FK_VIOLATION", entries);
  }

  // ── Unique keys ───────────────────────────────────────────────────────────

  private List<Map<String, Object>> unique(ConstraintViolation e) {
    Unique key = resolve(e);
    if (key.fields.isEmpty()) {
      return List.of(
          RequestException.entry(
              "",
              "Value must be unique",
              "UNIQUE",
              e.name() == null ? Map.of() : Map.of("index", e.name())));
    }
    String message =
        key.message != null
            ? key.message
            : key.fields.size() == 1
                ? "Value must be unique"
                : "The combination of " + quoted(key.fields) + " must be unique";
    Map<String, Object> params = new LinkedHashMap<>();
    if (key.index != null) {
      params.put("index", key.index);
    }
    params.put("fields", key.fields);
    List<Map<String, Object>> entries = entries(key.fields, message, "UNIQUE", params);
    if (key.message != null) {
      entries.forEach(entry -> entry.put("custom", true));
    }
    return entries;
  }

  private Unique resolve(ConstraintViolation e) {
    if (table.toldId() != null && MongoStore.PRIMARY.equals(e.name())) {
      return new Unique(null, List.of(table.toldId()));
    }
    if (e.name() != null && (e.name().endsWith("_pkey") || e.name().equals("PRIMARY")
            || e.name().equals(MongoStore.PRIMARY))) {
      return new Unique("primaryKey", table.primaryKey());
    }
    for (WriteLayout.Unique unique : layout.uniques) {
      if (unique.names().contains(e.name())) {
        return Unique.of(unique);
      }
    }
    for (WriteLayout.Unique unique : layout.uniques) {
      if (same(unique.columns(), e.columns())) {
        return Unique.of(unique);
      }
    }
    List<String> fields = e.columns().stream().map(this::path).toList();
    return same(table.primaryKey(), fields)
        ? new Unique("primaryKey", table.primaryKey())
        : new Unique(null, fields);
  }

  // ── Foreign keys ──────────────────────────────────────────────────────────

  private List<Map<String, Object>> missing(ConstraintViolation e) {
    if (e.columns().isEmpty()) {
      return layout.foreignKeys.stream()
          .filter(key -> key.name() != null && key.name().equals(e.name()))
          .findFirst()
          .map(key -> missing(key, false))
          .orElseGet(this::anyMissing);
    }
    WriteLayout.ForeignKey found = null;
    for (WriteLayout.ForeignKey key : layout.foreignKeys) {
      if (same(key.columns(), e.columns())) {
        found = key;
        break;
      }
      if (found == null && key.columns().contains(e.columns().get(0))) {
        found = key;
      }
    }
    if (found != null) {
      return missing(found, false);
    }
    List<String> fields = e.columns().stream().map(this::path).toList();
    return entries(
        fields, "References a non-existent record", "FK_MISSING", Map.of("fields", fields));
  }

  /** The database did not say which key it was. */
  private List<Map<String, Object>> anyMissing() {
    List<Map<String, Object>> out = new ArrayList<>();
    layout.foreignKeys.forEach(key -> out.addAll(missing(key, layout.foreignKeys.size() > 1)));
    return out.isEmpty()
        ? List.of(
            RequestException.entry("", "References a non-existent record", "FK_MISSING", null))
        : out;
  }

  private static List<Map<String, Object>> missing(WriteLayout.ForeignKey key, boolean ambiguous) {
    String message =
        (key.fields().size() == 1 ? "References" : quoted(key.fields()) + " reference")
            + " a non-existent record in \"" + key.target() + "\"";
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("fields", key.fields());
    params.put("target", key.target());
    if (ambiguous) {
      params.put("ambiguous", true);
    }
    return entries(key.fields(), message, "FK_MISSING", params);
  }

  private Map<String, Object> referenced(ConstraintViolation e, String verb) {
    return referenced(table, verb, e.referencedBy(), "records", null);
  }

  /**
   * @param from the table with the referring rows, or null
   * @param rows what they are called, with their number where it is known
   * @param fields those that refer, or null
   */
  static Map<String, Object> referenced(
      AtTable table, String verb, String from, String rows, List<String> fields) {
    Map<String, Object> params = new LinkedHashMap<>();
    params.put("table", table.name());
    if (from != null) {
      params.put("referencedBy", from);
    }
    if (fields != null) {
      params.put("fields", fields);
    }
    String by =
        from == null
            ? "child records"
            : rows + " in \"" + from + "\""
                + (fields == null ? "" : " (" + String.join(", ", fields) + ")");
    return RequestException.entry(
        table.name(),
        "Cannot " + verb + " \"" + table.name() + "\": referenced by " + by + " (RESTRICT)",
        "FK_RESTRICT",
        params);
  }

  // ── Fields ────────────────────────────────────────────────────────────────

  private static List<Map<String, Object>> entries(
      List<String> fields, String message, String code, Map<String, Object> params) {
    return fields.stream().map(at -> RequestException.entry(at, message, code, params)).toList();
  }

  private static String quoted(List<String> names) {
    return "\"" + String.join("\", \"", names) + "\"";
  }

  private String path(String column) {
    return paths.getOrDefault(column, column);
  }

  private static boolean same(List<String> a, List<String> b) {
    return a.size() == b.size() && new HashSet<>(a).equals(new HashSet<>(b));
  }
}
