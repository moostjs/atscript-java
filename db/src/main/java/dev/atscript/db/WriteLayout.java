package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What the writes of a table do beside storing what they are given, as generated. */
final class WriteLayout {
  /**
   * A value filled in where a row has none: {@code value}, or what {@code function} makes; {@code
   * text} for a time in a field for text.
   */
  record Default(String path, Object value, String function, boolean text) {}

  /**
   * @param refers the fields of the target
   * @param to its columns, where the database does not tell which key is wrong
   * @param type the type of the target, or null if the models do not have it
   * @param looked whether the application has to look for the row
   * @param name what the database calls it, or null
   */
  record ForeignKey(
      List<String> fields, List<String> columns, String target, List<String> refers,
      List<String> to, AtNode type, boolean looked, String name) {}

  /**
   * Rows of another table that refer to those of this one by {@code to}, where it is up to the
   * application what becomes of them when a row goes.
   */
  record Reference(
      AtNode table, List<String> fields, List<String> to, String onDelete,
      Map<String, Object> defaults) {}

  /**
   * {@code names}: what the database may call the index; {@code message}: what the app tells whoever
   * gives a value that is taken, or null.
   */
  record Unique(
      String name, List<String> names, List<String> fields, List<String> columns, String message) {}

  final List<Default> defaults;
  final List<String> now;
  final Set<String> count;
  final Set<String> insertOnly;
  final Set<String> createOnly;
  final Set<String> updateOnly;
  final Set<String> merge;
  final Set<String> arrays;
  final Set<String> exempt;
  final List<String> ignored;
  final List<String> secrets;
  final List<String> requiredOnInsert;
  final List<String> requiredOnReplace;
  final List<ForeignKey> foreignKeys;
  final List<Reference> references;
  final List<Unique> uniques;
  final int depth;

  private final Map<String, Object> raw;

  WriteLayout(Map<String, Object> raw) {
    this.raw = raw;
    defaults =
        list("defaults").stream()
            .map(Values::object)
            .map(
                d ->
                    new Default(
                        (String) d.get("path"), d.get("value"), (String) d.get("fn"),
                        d.containsKey("text")))
            .toList();
    now = strings(raw, "now");
    count = Set.copyOf(strings(raw, "count"));
    insertOnly = Set.copyOf(strings(raw, "insertOnly"));
    createOnly = Set.copyOf(strings(raw, "createOnly"));
    updateOnly = Set.copyOf(strings(raw, "updateOnly"));
    merge = Set.copyOf(strings(raw, "merge"));
    arrays = Set.copyOf(strings(raw, "arrays"));
    exempt = Set.copyOf(strings(raw, "exempt"));
    ignored = strings(raw, "ignored");
    secrets = strings(raw, "secrets");
    requiredOnInsert = strings(raw, "requiredOnInsert");
    requiredOnReplace = strings(raw, "requiredOnReplace");
    foreignKeys =
        list("foreignKeys").stream()
            .map(Values::object)
            .map(
                f ->
                    new ForeignKey(
                        strings(f, "fields"),
                        strings(f, "columns"),
                        (String) f.get("target"),
                        strings(f, "refers"),
                        strings(f, "to"),
                        (AtNode) f.get("table"),
                        f.containsKey("looked"),
                        (String) f.get("name")))
            .toList();
    references =
        list("references").stream()
            .map(Values::object)
            .map(
                r ->
                    new Reference(
                        (AtNode) r.get("table"),
                        strings(r, "fields"),
                        strings(r, "to"),
                        (String) r.get("onDelete"),
                        Values.object(r.get("defaults"))))
            .toList();
    uniques =
        list("uniques").stream()
            .map(Values::object)
            .map(
                u ->
                    new Unique(
                        (String) u.get("name"),
                        strings(u, "names"),
                        strings(u, "fields"),
                        strings(u, "columns"),
                        (String) u.get("message")))
            .toList();
    depth = ((Number) raw.getOrDefault("depth", 0)).intValue();
  }

  /** Whether a change of the field alone leaves the version as it is. */
  boolean exempt(String path) {
    if (exempt.isEmpty()) {
      return false;
    }
    for (int dot = path.length(); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      if (exempt.contains(path.substring(0, dot))) {
        return true;
      }
    }
    return false;
  }

  private List<?> list(String key) {
    return (List<?>) raw.getOrDefault(key, List.of());
  }

  private static List<String> strings(Map<String, Object> raw, String key) {
    return ((List<?>) raw.getOrDefault(key, List.of())).stream().map(String.class::cast).toList();
  }

  /** No rules at all: a table generated without them. */
  static WriteLayout none() {
    return new WriteLayout(new HashMap<>());
  }
}
