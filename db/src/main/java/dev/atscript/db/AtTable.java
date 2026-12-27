package dev.atscript.db;

import dev.atscript.AtNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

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

  /**
   * A field that leads to rows of another table: those that hold in their fields {@code remote} what
   * a row of this one holds in its fields {@code local}.
   *
   * @param many whether there may be several
   * @param filterable whether clients may filter by the related rows
   * @param filter what a row must meet to be related, or null
   * @param via the table in between, or null
   */
  public record Relation(
      String name,
      String direction,
      boolean many,
      boolean filterable,
      AtNode target,
      List<String> local,
      List<String> remote,
      Map<String, Object> filter,
      Via via) {}

  /**
   * A table that connects two others: its fields {@code local} hold those of the table with the
   * relation, its fields {@code remote} those of the related one.
   */
  public record Via(
      AtNode type, List<String> local, List<String> remote, Map<String, Object> filter) {}

  private final AtNode type;
  private final Map<String, Object> layout;
  private final Dialect dialect;
  private final Map<String, AtColumn> columns;
  private final Map<String, Empty> objects;
  private final List<RowId> rowIds;
  private final List<RowId> openIds;
  private final List<Relation> relations;
  private final Set<String> inside;
  private final WriteLayout writes;
  private final TextSearch search;
  private final GeoSearch geo;
  private final VectorSearch vectors;
  private final boolean sealed;
  private final HostFields host;
  private final String offline;
  private final RowOwner.Ownership ownership;
  private final Map<String, List<AtColumn>> below = new HashMap<>();

  /** This table and those its relations lead to, made when they are asked for. */
  private final Map<AtNode, AtTable> known;

  /** Objects a patch does not change field by field: a new one takes their place. */
  private final Set<String> wholeObjects;

  private volatile FieldGate gate;
  private volatile HiddenObjects hidden;

  private AtTable(AtNode type, Map<AtNode, AtTable> known) {
    this.type = type;
    this.known = known;
    this.layout = type.layout();
    this.dialect = Dialect.of((String) layout.get("dialect"));
    boolean manualFilters = "manual".equals(type.meta("db.table.filterable"));
    boolean manualSorts = "manual".equals(type.meta("db.table.sortable"));
    Map<String, AtColumn> columns = new LinkedHashMap<>();
    for (Object raw : list("columns")) {
      AtColumn column = new AtColumn(object(raw), dialect, manualFilters, manualSorts);
      columns.put(column.path(), column);
    }
    Map<String, Empty> objects = new LinkedHashMap<>();
    Set<String> whole = new java.util.HashSet<>();
    for (Object raw : list("objects")) {
      Map<String, Object> object = object(raw);
      objects.put(
          (String) object.get("path"),
          Empty.valueOf(((String) object.get("empty")).toUpperCase(java.util.Locale.ROOT)));
      if (object.containsKey("whole")) {
        whole.add((String) object.get("path"));
      }
    }
    this.wholeObjects = Set.copyOf(whole);
    List<RowId> rowIds = new ArrayList<>();
    for (Object raw : list("ids")) {
      rowIds.add(new RowId(strings(object(raw).get("fields")), (String) object(raw).get("source")));
    }
    List<Relation> relations = new ArrayList<>();
    for (Object raw : list("relations")) {
      Map<String, Object> r = object(raw);
      Map<String, Object> via = object(r.get("via"));
      relations.add(
          new Relation(
              (String) r.get("name"),
              (String) r.get("direction"),
              (Boolean) r.get("isArray"),
              r.containsKey("filterable"),
              (AtNode) r.get("target"),
              strings(r.get("local")),
              strings(r.get("remote")),
              object(r.get("filter")),
              via == null
                  ? null
                  : new Via(
                      (AtNode) via.get("target"),
                      strings(via.get("local")),
                      strings(via.get("remote")),
                      object(via.get("filter")))));
    }
    for (String path : objects.keySet()) {
      below.put(
          path,
          columns.values().stream().filter(c -> c.path().startsWith(path + ".")).toList());
    }
    this.columns = Collections.unmodifiableMap(columns);
    this.objects = Collections.unmodifiableMap(objects);
    this.rowIds = List.copyOf(rowIds);
    Set<String> secrets = writeOnly();
    this.openIds =
        this.rowIds.stream()
            .filter(id -> id.fields().stream().noneMatch(field -> within(secrets, field)))
            .toList();
    this.relations = List.copyOf(relations);
    Object writes = layout.get("writes");
    this.writes = writes == null ? WriteLayout.none() : new WriteLayout(object(writes));
    this.inside = Set.copyOf(strings(layout.getOrDefault("inside", List.of())));
    this.search = new TextSearch(this, list("search"), list("searchable"));
    this.geo = new GeoSearch(this, list("geo"));
    this.vectors = new VectorSearch(this, list("vectors"));
    this.host = new HostFields(this, object(layout.getOrDefault("host", Map.of())));
    this.sealed = columns.values().stream().anyMatch(AtColumn::encrypted);
    this.ownership = RowOwner.Ownership.of(object(layout.get("owner")));
    // (clients get encrypted fields in plain text; the compiler refuses such a model)
    this.offline = sealed ? null : Offline.of(type, !primaryKey().isEmpty());
  }

  /**
   * The table of a model.
   *
   * @throws IllegalArgumentException for a type that is no table, or one generated without a
   *     database
   */
  public static AtTable of(AtNode type) {
    return of(type, new ConcurrentHashMap<>());
  }

  private static AtTable of(AtNode type, Map<AtNode, AtTable> known) {
    AtTable table = known.get(type);
    if (table == null) {
      if (type.layout() == null) {
        throw new IllegalArgumentException(
            type.id()
                + " has no table layout: it is no @db.table, or its atscript.config names no db");
      }
      AtTable made = new AtTable(type, known);
      table = known.putIfAbsent(type, made);
      table = table == null ? made : table;
    }
    return table;
  }

  /** A table this one is linked with, by its type. */
  AtTable linked(AtNode type) {
    return of(type, known);
  }

  /** The table a relation leads to. */
  public AtTable related(Relation relation) {
    return of(relation.target(), known);
  }

  /** The table in between, of a relation that has one. */
  AtTable between(Relation relation) {
    return of(relation.via().type(), known);
  }

  public AtNode type() {
    return type;
  }

  /** Whether the database takes texts in this column for equal only if they are the same. */
  public boolean exactTexts(AtColumn column) {
    return dialect.exactTexts() && column.type().meta("db.column.collate") == null;
  }

  /** The database the table is in. */
  Dialect dialect() {
    return dialect;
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

  /**
   * Whether its rows are only ever inserted and read, as those of {@code @db.table.appendOnly} and
   * {@code @db.mongo.timeseries}: no request changes or removes one.
   */
  public boolean insertOnly() {
    return insertOnlyBy() != null;
  }

  /** What makes it a table whose rows are only inserted, or null. */
  InsertOnly insertOnlyBy() {
    return timeSeries()
        ? InsertOnly.SERIES
        : layout.containsKey("appendOnly") ? InsertOnly.APPEND : null;
  }

  /** Whether it is one of {@code @db.mongo.timeseries}, whose rows have no id. */
  boolean timeSeries() {
    return layout.containsKey("series");
  }

  /** The field an insert answers with, where that is not the primary key; else null. */
  String toldId() {
    return (String) layout.get("told");
  }

  /** Whether MongoDB writes to it in no transaction, as to those of {@code @db.mongo.capped}. */
  boolean capped() {
    return layout.containsKey("capped");
  }

  /** What MongoDB makes the collection of such a table with: {@code timeseries} and more. */
  Map<String, Object> series() {
    Map<String, Object> series = object(layout.get("series"));
    return series == null ? null : object(series.get("create"));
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

  /**
   * What a client may keep of the rows for the time without a network: {@code "seen"}, {@code "all"},
   * or null for nothing.
   */
  public String offline() {
    return offline;
  }

  /** The fields clients address rows by. */
  public List<String> preferredId() {
    return strings(layout.get("preferredId"));
  }

  /** The primary key, then each unique index. */
  public List<RowId> rowIds() {
    return rowIds;
  }

  /** Those a client may name a row by: none with a {@code @db.writeOnly} field. */
  public List<RowId> openIds() {
    return openIds;
  }

  private static boolean within(Set<String> fields, String path) {
    return fields.stream().anyMatch(field -> path.equals(field) || path.startsWith(field + "."));
  }

  /** The field counting the changes of a row, or null. */
  public String versionColumn() {
    return (String) layout.get("version");
  }

  public List<Relation> relations() {
    return relations;
  }

  /** What finds rows by their distance. */
  GeoSearch geo() {
    return geo;
  }

  /** What finds rows by their meaning. */
  VectorSearch vectors() {
    return vectors;
  }

  /** Whose its rows are, or null when they belong to nobody. */
  RowOwner.Ownership ownership() {
    return ownership;
  }

  /** Whether its rows belong to owners ({@code @db.table.ownedBy}), or those of a view it reads do. */
  public boolean owned() {
    return ownership != null;
  }

  /** Whether it has {@code @db.encrypted} fields. */
  boolean sealed() {
    return sealed;
  }

  /** Known paths without a column of their own: those inside JSON columns. */
  Set<String> inside() {
    return inside;
  }

  HiddenObjects hiddenObjects() {
    HiddenObjects known = hidden;
    return known != null ? known : (hidden = new HiddenObjects(this));
  }

  /** The fields that are never read back, as annotated: those inside JSON columns too. */
  Set<String> writeOnly() {
    return Set.copyOf(strings(layout.getOrDefault("writeOnly", List.of())));
  }

  /** Sets of columns ({@link AtColumn#name}) that no two rows share: a sort by one is total. */
  List<List<String>> unique() {
    return list("unique").stream().map(AtTable::strings).toList();
  }

  /** Whether the model has a field at {@code path}, stored or not. */
  public boolean exists(String path) {
    if (columns.containsKey(path)
        || objects.containsKey(path)
        || inside.contains(path)
        || host.has(path)) {
      return true;
    }
    Relation relation = relation(path);
    if (relation == null) {
      return false;
    }
    return relation.name().equals(path)
        || relation.target().layout() != null
            && related(relation).exists(path.substring(relation.name().length() + 1));
  }

  /** The fields that are computed from others, so that nobody writes them. */
  public Set<String> computed() {
    Set<String> out = new HashSet<>(host.names());
    columns.values().stream()
        .filter(column -> column.derived() || column.computed())
        .forEach(column -> out.add(column.path()));
    return out;
  }

  /** Whether the rules show the field and what it is computed from. */
  public boolean visible(String path, ReadRules rules) {
    if (rules == ReadRules.ALL) {
      return true;
    }
    if (!shown(path, rules)) {
      return false;
    }
    AtColumn column = columns.get(path);
    List<String> sources = column == null ? host.sources(path) : column.sources();
    return sources.stream().allMatch(source -> shown(source, rules));
  }

  /** Whether the rules show a field and every object around it. */
  private static boolean shown(String path, ReadRules rules) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!rules.visible(path.substring(0, dot))) {
        return false;
      }
    }
    return rules.visible(path);
  }

  /** The relation at {@code path} or around it, or null. */
  public Relation relation(String path) {
    for (Relation relation : relations) {
      if (path.startsWith(relation.name())
          && (path.length() == relation.name().length()
              || path.charAt(relation.name().length()) == '.')) {
        return relation;
      }
    }
    return null;
  }

  /** What clients may do with the fields. */
  FieldGate gate() {
    FieldGate known = gate;
    if (known == null) {
      known = new FieldGate(this);
      gate = known;
    }
    return known;
  }

  /** The relation of that name, or null. */
  Relation relationNamed(String name) {
    Relation relation = relation(name);
    return relation == null || !relation.name().equals(name) ? null : relation;
  }

  /** The columns of fields. */
  List<AtColumn> columns(List<String> paths) {
    return paths.stream().map(columns::get).toList();
  }

  /** The name in SQL, with the schema. */
  String quoted() {
    return (schema() == null ? "" : Sql.quote(schema()) + ".") + Sql.quote(name());
  }

  /** The column holding {@code path} inside its value, or null. */
  AtColumn columnAround(String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      AtColumn column = columns.get(path.substring(0, dot));
      if (column != null) {
        return column;
      }
    }
    return null;
  }

  /** The encrypted field a path is inside of, or null: it is stored as one value everywhere. */
  AtColumn sealedAround(String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      AtColumn column = columns.get(path.substring(0, dot));
      if (column != null && column.encrypted()) {
        return column;
      }
    }
    return null;
  }

  /** What a field is read by: its column or, of an object, those of its fields. */
  List<AtColumn> reading(String path) {
    AtColumn column = columns.get(path);
    if (column == null) {
      return below(path);
    }
    return dialect.documents()
        ? columns.values().stream()
            .filter(one -> one == column || one.path().startsWith(path + "."))
            .toList()
        : List.of(column);
  }

  boolean wholeObject(String path) {
    return wholeObjects.contains(path);
  }

  /** The fields right in an object that may be missing, objects as well. */
  List<String> optionalIn(String path) {
    List<String> out = new ArrayList<>();
    for (AtColumn column : below(path)) {
      if (!column.within() && column.optional() && column.path().indexOf('.', path.length() + 1) < 0) {
        out.add(column.path());
      }
    }
    objects.forEach(
        (at, empty) -> {
          if (empty != Empty.REQUIRED
              && at.startsWith(path + ".")
              && at.indexOf('.', path.length() + 1) < 0) {
            out.add(at);
          }
        });
    return out;
  }

  /** The columns of an object kept as columns. */
  List<AtColumn> below(String path) {
    return below.getOrDefault(path, List.of());
  }

  TextSearch search() {
    return search;
  }

  WriteLayout writes() {
    return writes;
  }

  /** The fields the application computes after a read. */
  HostFields host() {
    return host;
  }

  /** The table a view writes to, whose rows are its own; null for another view, and for a table. */
  public AtTable entry() {
    Map<String, Object> entry = object(layout.get("entry"));
    return entry == null ? null : of((AtNode) entry.get("target"), known);
  }

  /** The fields a view that writes to a table has beside those of the table. */
  public Set<String> own() {
    Map<String, Object> entry = object(layout.get("entry"));
    return entry == null ? Set.of() : Set.copyOf(strings(entry.get("own")));
  }

  /** The fields an insert, or else a change of a row, never sets: {@code @db.writable}. */
  public Set<String> neverSet(WriteAction action) {
    return action == WriteAction.INSERT ? writes.updateOnly : writes.createOnly;
  }

  /** Whether a patch changes the object at {@code path} field by field, not as a whole. */
  public boolean merges(String path) {
    return writes.merge.contains(path);
  }

  /**
   * The names of the fields right in the object at {@code path} if they are stored one by one, so that
   * a write can leave some of them as they are; none for a value that is stored as a whole.
   */
  public List<String> partsOf(String path) {
    AtNode at = type;
    for (String name : path.split("\\.")) {
      at = TypeShape.part(at, name);
      if (at == null) {
        return List.of();
      }
    }
    return TypeShape.parts(at);
  }

  /**
   * The outermost of some fields, each as it can be left by a replace: for one inside a value that is
   * stored as a whole that value. Without those a replace never takes from clients or keeps anyway.
   */
  Set<String> kept(Set<String> paths) {
    Set<String> whole = new HashSet<>();
    for (String path : paths) {
      int end = path.indexOf('.');
      String top = end < 0 ? path : path.substring(0, end);
      if (primaryKey().contains(top)
          || writes.insertOnly.contains(top)
          || writes.now.contains(top)
          || writes.count.contains(top)
          || top.equals(versionColumn())
          || relation(top) != null) {
        continue;
      }
      AtNode at = type;
      int from = 0;
      while (true) {
        int dot = path.indexOf('.', from);
        AtNode next = TypeShape.part(at, dot < 0 ? path.substring(from) : path.substring(from, dot));
        if (next == null && from == 0) {
          throw new IllegalArgumentException(
              "kept: \"" + path + "\" is no field of " + name());
        }
        if (next == null || dot < 0) {
          whole.add(next == null ? path.substring(0, from - 1) : path);
          break;
        }
        at = next;
        from = dot + 1;
      }
    }
    Set<String> out = new HashSet<>(whole);
    for (String path : whole) {
      for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
        if (whole.contains(path.substring(0, dot))) {
          out.remove(path);
          break;
        }
      }
    }
    return out;
  }

  /** The fields by which rows refer to others, for each foreign key. */
  public List<List<String>> foreignKeys() {
    return writes.foreignKeys.stream().map(WriteLayout.ForeignKey::fields).toList();
  }

  /**
   * The path of the field around {@code path} that is stored as one value, such as a list or
   * {@code @db.json}, or null. Rows show it whole or not at all.
   */
  public String storedIn(String path) {
    AtColumn column = dialect.documents() ? null : columnAround(path);
    return column == null ? null : column.path();
  }

  /** The paths of the fields right in an object, none for another field. */
  public List<String> fieldsIn(String path) {
    return pathsBelow(path)
        .filter(at -> at.indexOf('.', path.length() + 1) < 0 && storedIn(at) == null)
        .toList();
  }

  /** The paths of fields inside of the one at {@code path}. */
  Stream<String> pathsBelow(String path) {
    return Stream.of(columns.keySet(), objects.keySet(), inside)
        .flatMap(Set::stream)
        .filter(at -> at.startsWith(path + "."));
  }

  /** Whether it says which fields may be grouped by and which summed up. */
  boolean strict() {
    return columns.values().stream().anyMatch(column -> column.dimension() || column.measure());
  }

  /** Whether {@code name} means something in the table, so that no computed column may have it. */
  boolean names(String name) {
    return exists(name)
        || list("reserved").contains(name)
        || columns.values().stream().anyMatch(column -> column.name().equals(name));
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
