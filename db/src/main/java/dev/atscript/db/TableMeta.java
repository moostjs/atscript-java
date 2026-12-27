package dev.atscript.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

/**
 * What {@code GET /meta} answers: all a client knows about a table. It names only what this server
 * does; a client does not offer the rest.
 */
public final class TableMeta {
  static final List<String> QUERY_CONTROLS =
      List.of(
          "filter", "insights", "skip", "limit", "count", "sort", "nulls", "select", "search",
          "index", "fuzzy", "vector", "threshold", "rank", "snippet", "with", "actions", "groupBy", "rowOrder", "from");
  static final List<String> PAGES_CONTROLS =
      List.of(
          "filter", "page", "size", "sort", "nulls", "select", "search", "index", "fuzzy",
          "vector", "threshold", "rank", "snippet", "with", "actions");
  static final List<String> GEO_CONTROLS =
      List.of(
          "filter", "insights", "center", "maxDistance", "minDistance", "index", "select", "skip",
          "limit", "page", "size", "with", "actions");
  static final List<String> ONE_CONTROLS = List.of("select", "with", "actions");
  private static final List<String> BUCKET_UNITS =
      List.of("hour", "day", "week", "month", "quarter", "year");

  private TableMeta() {}

  /** The metadata of a table served for reading at {@code httpPath} ({@code /api/users}). */
  public static Map<String, Object> of(AtTable table, String httpPath) {
    return of(table, httpPath, ReadRules.ALL);
  }

  /** {@link #of(AtTable, String)} without the fields the rules hide. */
  public static Map<String, Object> of(AtTable table, String httpPath, ReadRules rules) {
    return of(table, httpPath, rules, Set.of());
  }

  /** {@code writes} are the things clients may do to the rows beside reading them. */
  public static Map<String, Object> of(
      AtTable table, String httpPath, ReadRules rules, Set<WriteAction> writes) {
    return of(table, httpPath, rules, writes, List.of(), id -> null);
  }

  /**
   * {@code actions} are those {@link TableActions#meta} tells. {@code paths} gives where another table
   * is served by the {@linkplain dev.atscript.AtNode#id id} of its type, or null: there clients look
   * for the rows a field may refer to.
   */
  public static Map<String, Object> of(
      AtTable table,
      String httpPath,
      ReadRules rules,
      Set<WriteAction> writes,
      List<Map<String, Object>> actions,
      UnaryOperator<String> paths) {
    return of(table, httpPath, rules, writes, actions, paths, Meanings.NONE);
  }

  /** {@code vectors}: whether searches by meaning are possible. */
  public static Map<String, Object> of(
      AtTable table,
      String httpPath,
      ReadRules rules,
      Set<WriteAction> writes,
      List<Map<String, Object>> actions,
      UnaryOperator<String> paths,
      Meanings vectors) {
    return of(table, httpPath, rules, rules, writes, actions, paths, vectors);
  }

  /**
   * The same with all fields, for one who takes out what is hidden: {@code rules} are only asked what
   * can be searched.
   */
  public static Map<String, Object> whole(
      AtTable table,
      String httpPath,
      ReadRules rules,
      Set<WriteAction> writes,
      List<Map<String, Object>> actions,
      UnaryOperator<String> paths,
      Meanings vectors) {
    return of(table, httpPath, ReadRules.ALL, rules, writes, actions, paths, vectors);
  }

  private static Map<String, Object> of(
      AtTable table,
      String httpPath,
      ReadRules shown,
      ReadRules rules,
      Set<WriteAction> writes,
      List<Map<String, Object>> actions,
      UnaryOperator<String> paths,
      Meanings vectors) {
    Map<String, Object> out = new LinkedHashMap<>();
    TextSearch search = table.search();
    out.put("searchable", search.available(rules));
    out.put("vectorSearchable", vectors == Meanings.COMPARED && table.vectors().available(rules));
    out.put("geoSearchable", table.geo().available(rules));
    List<Map<String, Object>> indexes = new ArrayList<>();
    search.indexes(rules).forEach(index -> indexes.add(index(index)));
    if (vectors == Meanings.COMPARED) {
      indexes.addAll(table.vectors().meta(rules));
    }
    out.put("searchIndexes", indexes);
    out.put("primaryKeys", table.primaryKey());
    out.put("preferredId", table.preferredId());
    out.put("relations", relations(table, shown));
    out.put("fields", fields(table, shown));
    out.put("type", type(table, httpPath, shown, paths));
    out.put("actions", actions);
    Map<String, Object> crud = new LinkedHashMap<>();
    Set<String> without = search.without(rules);
    if (vectors != Meanings.NONE && table.vectors().any(rules)) {
      without.remove("search");
    } else if (vectors == Meanings.NONE || table.vectors().exists()) {
      without.addAll(Set.of("vector", "threshold"));
      if (vectors != Meanings.NONE && !search.usable(rules)) {
        without.add("search");
      }
    }
    if (!rules.nestedTotals()) {
      without.add("from");
    }
    crud.put("query", QUERY_CONTROLS.stream().filter(name -> !without.contains(name)).toList());
    crud.put("pages", PAGES_CONTROLS.stream().filter(name -> !without.contains(name)).toList());
    // (one that only reads offers it all the same, as the other side does)
    if (!table.timeSeries() || !writes.contains(WriteAction.INSERT)) {
      crud.put("one", ONE_CONTROLS);
    }
    if (table.geo().any(rules)) {
      crud.put("geo", GEO_CONTROLS);
    }
    for (WriteAction action : writes) {
      if (table.insertOnly() && action != WriteAction.INSERT) {
        continue;
      }
      crud.put(
          action.name().toLowerCase(Locale.ROOT),
          action == WriteAction.INSERT && !table.timeSeries() ? List.of("onConflict") : List.of());
    }
    out.put("crud", crud);
    if (table.versionColumn() != null) {
      out.put("versionColumn", table.versionColumn());
    }
    out.put("bucketUnits", BUCKET_UNITS);
    out.put("aggregateFns", TotalsReader.FNS);
    out.put("aggregateExpressions", true);
    out.put("conditionalAggregates", true);
    out.put("distinctFieldLists", true);
    out.put("nestedAggregates", rules.nestedTotals());
    out.put("nullsPlacement", true);
    if (Offline.ALL.equals(table.offline()) && table.dialect().emptyValues() != null) {
      out.put("emptyValues", table.dialect().emptyValues());
    }
    if (table.offline() != null) {
      out.put("offline", table.offline());
    }
    return out;
  }

  /**
   * The same, of a table or a list, where a query may also come in the body of a POST: {@code {"q":
   * "…"}}.
   */
  public static Map<String, Object> readByPost(Map<String, Object> meta) {
    Map<String, Object> out = new LinkedHashMap<>();
    meta.forEach(
        (key, value) -> {
          out.put(key, value);
          if (key.equals("crud")) {
            out.put("readsByPost", true);
          }
        });
    return out;
  }

  /**
   * The same for a client that works on the rows of one owner ({@code @db.table.ownedBy}): the server
   * fills the owner in, so a form need not ask for it.
   */
  public static Map<String, Object> ofOwner(AtTable table, Map<String, Object> meta) {
    if (table.ownership() == null || table.ownership().fields() == null) {
      return meta;
    }
    Map<String, Object> fields = new LinkedHashMap<>(Values.object(meta.get("fields")));
    for (RowOwner.Field owner : table.ownership().fields()) {
      fields.computeIfPresent(
          owner.path(),
          (path, told) -> {
            Map<String, Object> field = new LinkedHashMap<>(Values.object(told));
            field.put("readOnly", true);
            return field;
          });
    }
    Map<String, Object> out = new LinkedHashMap<>(meta);
    out.put("fields", fields);
    return out;
  }

  private static Map<String, Object> index(SearchIndex index) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("name", index.name);
    if (index.key != null) {
      out.put("aliases", List.of(index.key));
    }
    out.put("description", index.description);
    out.put("type", "text");
    out.put("isDefault", index.byDefault);
    return out;
  }

  private static List<Map<String, Object>> relations(AtTable table, ReadRules rules) {
    List<Map<String, Object>> out = new ArrayList<>();
    for (AtTable.Relation relation : table.relations()) {
      if (table.visible(relation.name(), rules)) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("name", relation.name());
        entry.put("direction", relation.direction());
        entry.put("isArray", relation.many());
        flag(entry, "filterable", relation.filterable());
        out.add(entry);
      }
    }
    return out;
  }

  private static Map<String, Object> fields(AtTable table, ReadRules rules) {
    Map<String, Object> out = new LinkedHashMap<>();
    FieldGate gate = new FieldGate(table);
    List<String> searched =
        Offline.ALL.equals(table.offline()) ? table.search().searched() : List.of();
    for (AtColumn column : table.columns().values()) {
      if (!table.visible(column.path(), rules)) {
        continue;
      }
      Map<String, Object> field = new LinkedHashMap<>();
      field.put("sortable", column.sortable());
      field.put("filterable", column.filterable());
      if (!column.filterOps().isEmpty()) {
        field.put("filterOps", column.filterOps());
      }
      flag(field, "indexed", column.indexed());
      flag(field, "encrypted", column.encrypted());
      flag(field, "geo", table.geo().indexed(column));
      flag(field, "writeOnly", column.writeOnly());
      flag(field, "groupable", gate.groupable(column));
      flag(field, "bucketable", gate.bucketable(column));
      flag(field, "numeric", FieldGate.numeric(column));
      flag(field, "derived", column.derived());
      flag(field, "computed", column.computed());
      flag(
          field,
          "readOnly",
          column.derived()
              || column.computed()
              || table.own().contains(column.path().split("\\.", 2)[0]));
      flag(field, "searchable", searched.contains(column.path()));
      out.put(column.path(), field);
    }
    for (String name : table.host().names()) {
      if (table.visible(name, rules)) {
        Map<String, Object> field = new LinkedHashMap<>();
        field.put("sortable", false);
        field.put("filterable", false);
        field.put("hostComputed", true);
        field.put("readOnly", true);
        out.put(name, field);
      }
    }
    return out;
  }

  private static void flag(Map<String, Object> field, String name, boolean on) {
    if (on) {
      field.put(name, true);
    }
  }

  /** The type, telling clients where its own rows are. */
  private static Map<String, Object> type(
      AtTable table, String httpPath, ReadRules rules, UnaryOperator<String> paths) {
    return at(
        httpPath,
        located(
            rules == ReadRules.ALL ? table.served() : prune(table.served(), "", table, rules),
            paths));
  }

  /** A served type whose rows are at {@code httpPath}, or null for no path to tell. */
  static Map<String, Object> at(String httpPath, Object served) {
    Map<String, Object> out = new LinkedHashMap<>();
    ((Map<?, ?>) served).forEach((key, value) -> out.put((String) key, value));
    Map<String, Object> metadata = new LinkedHashMap<>();
    ((Map<?, ?>) out.get("metadata")).forEach((key, value) -> metadata.put((String) key, value));
    if (httpPath != null) {
      metadata.put("db.http.path", httpPath);
    }
    out.put("metadata", metadata);
    return out;
  }

  /** A served type that tells where the tables it refers to are. */
  static Object located(Object type, UnaryOperator<String> paths) {
    if (type instanceof List<?> list) {
      return list.stream().map(item -> located(item, paths)).toList();
    }
    if (!(type instanceof Map<?, ?> map)) {
      return type;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    map.forEach((key, value) -> out.put((String) key, located(value, paths)));
    // (a type that is only named, not written out)
    if (out.size() == 2
        && out.get("id") instanceof String id
        && out.get("metadata") instanceof Map<?, ?> metadata
        && paths.apply(id) != null) {
      Map<String, Object> own = new LinkedHashMap<>();
      metadata.forEach((key, value) -> own.put((String) key, value));
      own.put("db.http.path", paths.apply(id));
      out.put("metadata", own);
    }
    return out;
  }

  /** A served type without the fields hidden from {@code path} on, through lists and unions. */
  private static Object prune(Object type, String path, AtTable table, ReadRules rules) {
    if (type instanceof List<?> list) {
      return list.stream().map(item -> prune(item, path, table, rules)).toList();
    }
    if (!(type instanceof Map<?, ?> map)) {
      return type;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    map.forEach(
        (key, value) -> {
          switch ((String) key) {
            case "type", "of", "items" ->
                out.put((String) key, prune(value, path, table, rules));
            case "props" -> {
              Map<String, Object> props = new LinkedHashMap<>();
              ((Map<?, ?>) value)
                  .forEach(
                      (name, prop) -> {
                        String at = path.isEmpty() ? (String) name : path + "." + name;
                        if (table.visible(at, rules)) {
                          props.put((String) name, prune(prop, at, table, rules));
                        }
                      });
              out.put("props", props);
            }
            default -> out.put((String) key, value);
          }
        });
    return out;
  }
}
