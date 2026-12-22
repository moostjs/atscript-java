package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How a model is stored: its table, columns and keys. Immutable. Decided when the classes are
 * generated, by the same code that creates the tables.
 */
public final class AtTable {
  /** What addresses one row: the primary key or a unique index. */
  public record RowId(List<String> fields, String source) {
    public boolean primary() {
      return "primaryKey".equals(source);
    }
  }

  /** What an object kept as columns stands for when all of them are null. */
  public enum Empty {
    REQUIRED,
    NULLABLE,
    PARTIAL
  }

  /** A field that leads to rows of another table. */
  public record Relation(String name, String direction, boolean many, AtNode target) {}

  private final AtNode type;
  private final Map<String, Object> layout;
  private final Map<String, AtColumn> columns;
  private final Map<String, Empty> objects;
  private final List<RowId> rowIds;
  private final List<Relation> relations;
  private final Set<String> inside;
  private final WriteLayout writes;
  private final Map<String, List<AtColumn>> below = new HashMap<>();

  private AtTable(AtNode type) {
    this.type = type;
    this.layout = type.layout();
    boolean manualFilters = "manual".equals(type.meta("db.table.filterable"));
    boolean manualSorts = "manual".equals(type.meta("db.table.sortable"));
    Map<String, AtColumn> columns = new LinkedHashMap<>();
    for (Object raw : list("columns")) {
      AtColumn column = new AtColumn(object(raw), manualFilters, manualSorts);
      columns.put(column.path(), column);
    }
    Map<String, Empty> objects = new LinkedHashMap<>();
    for (Object raw : list("objects")) {
      Map<String, Object> object = object(raw);
      objects.put(
          (String) object.get("path"),
          Empty.valueOf(((String) object.get("empty")).toUpperCase(java.util.Locale.ROOT)));
    }
    List<RowId> rowIds = new ArrayList<>();
    for (Object raw : list("ids")) {
      rowIds.add(new RowId(strings(object(raw).get("fields")), (String) object(raw).get("source")));
    }
    List<Relation> relations = new ArrayList<>();
    for (Object raw : list("relations")) {
      Map<String, Object> r = object(raw);
      relations.add(
          new Relation(
              (String) r.get("name"), (String) r.get("direction"), (Boolean) r.get("isArray"),
              (AtNode) r.get("target")));
    }
    for (String path : objects.keySet()) {
      below.put(
          path,
          columns.values().stream().filter(c -> c.path().startsWith(path + ".")).toList());
    }
    this.columns = Collections.unmodifiableMap(columns);
    this.objects = Collections.unmodifiableMap(objects);
    this.rowIds = List.copyOf(rowIds);
    this.relations = List.copyOf(relations);
    Object writes = layout.get("writes");
    this.writes = writes == null ? WriteLayout.none() : new WriteLayout(object(writes));
    this.inside = Set.copyOf(strings(layout.getOrDefault("inside", List.of())));
  }

  /**
   * The table of a model.
   *
   * @throws IllegalArgumentException for a type that is no table, or one generated without a
   *     database
   */
  public static AtTable of(AtNode type) {
    if (type.layout() == null) {
      throw new IllegalArgumentException(
          type.id() + " has no table layout: it is no @db.table, or its atscript.config names no db");
    }
    return new AtTable(type);
  }

  public AtNode type() {
    return type;
  }

  public String name() {
    return (String) layout.get("name");
  }

  /** The schema, or null for the connection's own. */
  public String schema() {
    return (String) layout.get("schema");
  }

  public boolean view() {
    return layout.containsKey("view");
  }

  /** The columns by field path, in the order of the model. */
  public Map<String, AtColumn> columns() {
    return columns;
  }

  /** The objects kept as columns, by path; an outer one before those in it. */
  public Map<String, Empty> objects() {
    return objects;
  }

  public List<String> primaryKey() {
    return strings(layout.get("primaryKey"));
  }

  /** The fields clients address rows by. */
  public List<String> preferredId() {
    return strings(layout.get("preferredId"));
  }

  /** The primary key, then each unique index. */
  public List<RowId> rowIds() {
    return rowIds;
  }

  /** The field counting the changes of a row, or null. */
  public String versionColumn() {
    return (String) layout.get("version");
  }

  public List<Relation> relations() {
    return relations;
  }

  /** Known paths without a column of their own: those inside JSON columns. */
  Set<String> inside() {
    return inside;
  }

  /** Sets of columns ({@link AtColumn#name}) that no two rows share: a sort by one is total. */
  List<List<String>> unique() {
    return list("unique").stream().map(AtTable::strings).toList();
  }

  /** Whether the model has a field at {@code path}, stored or not. */
  boolean exists(String path) {
    if (columns.containsKey(path) || objects.containsKey(path) || inside.contains(path)) {
      return true;
    }
    Relation relation = relation(path);
    if (relation == null) {
      return false;
    }
    return relation.name().equals(path)
        || relation.target().layout() != null
            && of(relation.target()).exists(path.substring(relation.name().length() + 1));
  }

  /** Whether the rules show the field and every object around it. */
  boolean visible(String path, ReadRules rules) {
    if (rules == ReadRules.ALL) {
      return true;
    }
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!rules.visible(path.substring(0, dot))) {
        return false;
      }
    }
    return rules.visible(path);
  }

  /** The relation at {@code path} or around it, or null. */
  Relation relation(String path) {
    for (Relation relation : relations) {
      if (path.startsWith(relation.name())
          && (path.length() == relation.name().length()
              || path.charAt(relation.name().length()) == '.')) {
        return relation;
      }
    }
    return null;
  }

  /** The column holding {@code path} inside its value, or null. */
  AtColumn columnAround(String path) {
    for (int dot = path.lastIndexOf('.'); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      AtColumn column = columns.get(path.substring(0, dot));
      if (column != null) {
        return column;
      }
    }
    return null;
  }

  /** The columns of an object kept as columns. */
  List<AtColumn> below(String path) {
    return below.getOrDefault(path, List.of());
  }

  WriteLayout writes() {
    return writes;
  }

  /** The fields the application computes after a read. */
  List<String> hostFields() {
    return strings(layout.getOrDefault("host", List.of()));
  }

  /** The type clients get, as plain values. */
  Map<String, Object> served() {
    return object(layout.get("served"));
  }

  private List<?> list(String key) {
    return (List<?>) layout.getOrDefault(key, List.of());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  private static List<String> strings(Object raw) {
    return ((List<?>) raw).stream().map(String.class::cast).toList();
  }
}
