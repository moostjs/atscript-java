package dev.atscript.db;

import dev.atscript.AtDef;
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

  private static final Set<String> TIMES = Set.of("timestamp", "created", "updated");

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
  private final int bits;
  private final boolean json;
  private final boolean text;
  private final boolean point;
  private final boolean vector;
  private final boolean summed;
  private final boolean series;
  private final String collate;

  AtColumn(
      Map<String, Object> raw, Dialect dialect, boolean manualFilters, boolean manualSorts) {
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
    point = raw.containsKey("point");
    kinds = ValueKinds.of(this);
    String sql = sqlType.trim().toLowerCase(Locale.ROOT);
    json = sql.equals("json") || sql.equals("jsonb");
    text = raw.containsKey("text");
    vector = type.meta("db.search.vector") != null;
    bits = dialect.integerBits(sqlType.trim().toUpperCase(Locale.ROOT));
    summed = type.meta("db.agg.sum") != null || type.meta("db.agg.avg") != null;
    series = raw.containsKey("series");
    Object way = raw.getOrDefault("collate", type.meta("db.column.collate"));
    collate = way == null ? "binary" : way.toString();
  }

  /** A column of a query itself: a total, an expression. It is no field and has no {@link #type}. */
  private AtColumn(
      String path, String name, String design, ValueKinds kinds, String sqlType, boolean summed,
      AtColumn held) {
    raw = Map.of();
    this.path = path;
    this.name = name;
    this.design = design;
    storage = Storage.COLUMN;
    this.sqlType = sqlType;
    type = null;
    filterable = true;
    comparable = true;
    sortable = true;
    existsOnly = false;
    this.kinds = kinds;
    json = false;
    // (sums and averages are exact, and read as text)
    text = true;
    vector = false;
    point = false;
    bits = 0;
    this.summed = summed;
    series = held != null && held.series;
    collate = held == null ? "binary" : held.collate;
  }

  /** {@code sqlType}: that of a column the values are some of, or nothing. */
  static AtColumn computed(
      String path, String name, String design, ValueKinds kinds, String sqlType, boolean summed) {
    return new AtColumn(path, name, design, kinds, sqlType, summed, null);
  }

  /** A column of a query that holds values of the field {@code held}, or of none when it is null. */
  static AtColumn holding(
      AtColumn held, String path, String name, String design, ValueKinds kinds, String sqlType,
      boolean summed) {
    return new AtColumn(path, name, design, kinds, sqlType, summed, held);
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

  /** A number the database may give as text. */
  boolean text() {
    return text;
  }

  public boolean key() {
    return raw.containsKey("key");
  }

  /** Computed by the database from other fields. */
  public boolean derived() {
    return raw.containsKey("derived");
  }

  /** Computed by a view from other fields. */
  public boolean computed() {
    return raw.containsKey("computed");
  }

  /** The fields it is computed from. */
  @SuppressWarnings("unchecked")
  List<String> sources() {
    return (List<String>) raw.getOrDefault("sources", List.of());
  }

  public boolean indexed() {
    return raw.containsKey("indexed");
  }

  public boolean encrypted() {
    return raw.containsKey("encrypted");
  }

  /** Holds plain numbers, without those tagged as one of {@code but}. */
  private boolean number(Set<String> but) {
    AtDef def = type == null ? null : ValueKinds.soleMember(type).type();
    return "number".equals(design)
        && storage != Storage.JSON
        && !encrypted()
        && (def == null || def.tags().stream().noneMatch(but::contains));
  }

  /** Holds numbers an expression may count with: no exact ones, no times. */
  boolean operand() {
    return number(TIMES);
  }

  /** Holds plain numbers, times among them. */
  boolean number() {
    return number(Set.of());
  }

  /** Holds times: milliseconds since 1970. */
  boolean time() {
    return number() && type != null && ValueKinds.soleMember(type).type().tags().contains("timestamp");
  }

  /** Holds the time of a {@code @db.mongo.timeseries} table: MongoDB keeps a date there. */
  boolean series() {
    return series;
  }

  /** How the texts are compared: {@code binary}, {@code nocase} or {@code unicode}. */
  String collate() {
    return collate;
  }

  /** One of the fields the table may be grouped by, where it declares them. */
  public boolean dimension() {
    return "dimension".equals(raw.get("role"));
  }

  /** One of the fields the table may be summed up by, where it declares them. */
  public boolean measure() {
    return "measure".equals(raw.get("role"));
  }

  /** The field holding the currency or unit of this one, or null. */
  public String quantity() {
    return (String) raw.get("quantity");
  }

  /** The table and the column a view shows here unchanged, or null. */
  Object from() {
    return raw.get("from");
  }

  /** Never read back. */
  public boolean writeOnly() {
    return raw.containsKey("writeOnly");
  }

  /** Holds a write-only field inside its one value, so is never read back either. */
  public boolean sealed() {
    return raw.containsKey("sealed");
  }

  /** Whether it is inside of a list or of JSON that is kept as it was written. */
  boolean within() {
    return raw.containsKey("within");
  }

  /** Whether values are compared just as they are: those in JSON, by this name or a derived one. */
  boolean loose() {
    return within() || derived() && name().indexOf('.') > 0;
  }

  /** What fills the column in when a write leaves it out ({@code now}, {@code uuid}, …), or null. */
  public String defaultKind() {
    return (String) raw.get("default");
  }

  /** The first number a key that is counted up gets, where the application counts; or null. */
  Number start() {
    return (Number) raw.get("start");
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

  /** Whether the database has an order for the values. */
  boolean comparable() {
    return comparable;
  }

  /** The size of the whole numbers the column holds, 0 for no limit the database refuses. */
  int bits() {
    return bits;
  }

  private boolean narrow() {
    return bits > 0 && bits < 64;
  }

  /**
   * The SQL a compared value is given as. An untyped parameter takes the type of the column, so a
   * whole number past a small integer column would be an error instead of matching nothing.
   */
  String placeholder(Object value) {
    return narrow() && value instanceof Number n && Numbers.isIntegral(n) ? "CAST(? AS BIGINT)" : "?";
  }

  /** The SQL a list of values to compare with is given as. */
  String arrayPlaceholder() {
    return narrow() ? "CAST(? AS BIGINT[])" : "?";
  }

  /** Whether the values are sums or averages, or some of those. */
  boolean summed() {
    return summed;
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
    return existsOnly ? storedOps() : List.of();
  }

  /** The operators the database has for a JSON column. */
  List<String> storedOps() {
    return point() ? List.of("$exists", "$geoWithin") : List.of("$exists");
  }
}
