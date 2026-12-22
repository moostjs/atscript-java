package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.List;
import java.util.Map;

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

  private final String path;
  private final String name;
  private final String design;
  private final Storage storage;
  private final String sqlType;
  private final AtNode type;
  private final Map<String, Object> raw;
  private final boolean filterable;
  private final boolean sortable;
  private final boolean existsOnly;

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
    sortable =
        open
            && storage != Storage.JSON
            && !"json".equals(design)
            && !"array".equals(design)
            && (!manualSorts || type.metadata().containsKey("db.column.sortable"));
    existsOnly =
        !filterable
            && open
            && storage == Storage.JSON
            && (!manualFilters || type.metadata().containsKey("db.column.filterable"));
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
