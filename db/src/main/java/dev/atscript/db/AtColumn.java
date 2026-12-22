package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** One stored field of a table, and what a client may do with it. */
public final class AtColumn {
  /** How a field is kept. */
  public enum Storage {
    COLUMN,
    /** A column of its own for a field inside an object. */
    FLAT,
    /** The whole value in one JSON column. */
    JSON
  }

  private static final Set<String> NARROW_INTEGERS =
      Set.of("SMALLINT", "INT2", "SMALLSERIAL", "INTEGER", "INT", "INT4", "SERIAL");

  private final String path;
  private final String name;
  private final String design;
  private final Storage storage;
  private final String sqlType;
  private final AtNode type;
  private final Map<String, Object> raw;
  private final boolean filterable;
  private final boolean comparable;
  private final boolean sortable;
  private final boolean existsOnly;
  private final ValueKinds kinds;
  private final boolean narrow;
  private final boolean json;
  private final boolean numeric;
  private final boolean point;
  private final boolean vector;

  AtColumn(Map<String, Object> raw, boolean manualFilters, boolean manualSorts) {
    this.raw = raw;
    path = (String) raw.get("path");
    name = (String) raw.get("column");
    design = (String) raw.get("design");
    sqlType = (String) raw.get("sql");
    type = (AtNode) raw.get("node");
    Object kept = raw.get("storage");
    storage = kept == null ? Storage.COLUMN : "json".equals(kept) ? Storage.JSON : Storage.FLAT;
    boolean open = !encrypted() && !writeOnly();
    filterable =
        open
            && storage != Storage.JSON
            && (!manualFilters || type.metadata().containsKey("db.column.filterable"));
    comparable = storage != Storage.JSON && !"json".equals(design) && !"array".equals(design);
    sortable =
        open
            && comparable
            && (!manualSorts || type.metadata().containsKey("db.column.sortable"));
    existsOnly =
        !filterable
            && open
            && storage == Storage.JSON
            && (!manualFilters || type.metadata().containsKey("db.column.filterable"));
    kinds = ValueKinds.of(this);
    String sql = sqlType.trim().toLowerCase(Locale.ROOT);
    json = sql.equals("json") || sql.equals("jsonb");
    numeric = sql.startsWith("numeric") || sql.startsWith("decimal");
    vector = type.meta("db.search.vector") != null;
    point = raw.containsKey("point");
    narrow = NARROW_INTEGERS.contains(sqlType.trim().toUpperCase(Locale.ROOT));
  }

  /** The dotted path of the field in the model. */
  public String path() {
    return path;
  }

  /** The column in the database. */
  public String name() {
    return name;
  }

  /** The kind of value: {@code string}, {@code number}, {@code decimal}, {@code json}, … */
  public String design() {
    return design;
  }

  public Storage storage() {
    return storage;
  }

  /** The type schema sync gives the column. */
  public String sqlType() {
    return sqlType;
  }

  /** The type of the field, with its annotations. */
  public AtNode type() {
    return type;
  }

  /** May hold NULL. */
  public boolean optional() {
    return raw.containsKey("optional");
  }

  /** Declared by some members of a union only. */
  public boolean partial() {
    return raw.containsKey("partial");
  }

  public boolean key() {
    return raw.containsKey("key");
  }

  /** Computed by the database from other fields. */
  public boolean derived() {
    return raw.containsKey("derived");
  }

  public boolean indexed() {
    return raw.containsKey("indexed");
  }

  public boolean encrypted() {
    return raw.containsKey("encrypted");
  }

  /** Never read back. */
  public boolean writeOnly() {
    return raw.containsKey("writeOnly");
  }

  /** Holds a write-only field inside its one value, so is never read back either. */
  public boolean sealed() {
    return raw.containsKey("sealed");
  }

  /** What fills the column in when a write leaves it out ({@code now}, {@code uuid}, …), or null. */
  public String defaultKind() {
    return (String) raw.get("default");
  }

  /** Whether the database fills the default in. */
  boolean nativeDefault() {
    return raw.containsKey("native");
  }

  /** Whether the column is of a JSON type of the database, not text holding JSON. */
  boolean json() {
    return json;
  }

  /** Whether the values are points: JSON, or the type of PostGIS where that is installed. */
  boolean point() {
    return point;
  }

  /** Whether the values are lists for vector search: JSON, or the vector type where there is one. */
  boolean vector() {
    return vector;
  }

  /** Whether the column is of an exact decimal type. */
  boolean numeric() {
    return numeric;
  }

  /** Whether the database has an order for the values. */
  boolean comparable() {
    return comparable;
  }

  /**
   * The SQL a compared value is given as. An untyped parameter takes the type of the column, so a
   * whole number past a small integer column would be an error instead of matching nothing.
   */
  String placeholder(Object value) {
    return narrow && value instanceof Number n && Numbers.isIntegral(n) ? "CAST(? AS BIGINT)" : "?";
  }

  /** The SQL a list of values to compare with is given as. */
  String arrayPlaceholder() {
    return narrow ? "CAST(? AS BIGINT[])" : "?";
  }

  /** The values a filter may compare the column with. */
  ValueKinds kinds() {
    return kinds;
  }

  public boolean filterable() {
    return filterable;
  }

  public boolean sortable() {
    return sortable;
  }

  /** The only operators accepted on a field that is not filterable; empty for none. */
  public List<String> filterOps() {
    return existsOnly ? List.of("$exists") : List.of();
  }
}
