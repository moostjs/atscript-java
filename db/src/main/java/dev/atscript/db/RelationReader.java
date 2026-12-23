package dev.atscript.db;

import dev.atscript.db.AtTable.Relation;
import dev.atscript.db.AtTable.Via;
import dev.atscript.db.RowSource.Found;
import dev.atscript.db.Sorting.Key;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Loads related rows ({@code $with}): one statement for each relation, for all the rows together.
 */
final class RelationReader {
  /** A relation to load, checked: what of the related rows, and what of the rows related to them. */
  record Load(
      Relation relation,
      RowSource source,
      Map<String, Object> filter,
      List<Key> order,
      Long limit,
      Long skip,
      List<AtColumn> shown,
      ReadRules rules,
      List<Load> with) {}

  private final Database database;
  private final Map<AtTable, RowSource> sources = new ConcurrentHashMap<>();

  RelationReader(Database database) {
    this.database = database;
  }

  RowSource source(AtTable table) {
    RowSource known = sources.get(table);
    return known != null ? known : sources.computeIfAbsent(table, t -> RowSource.of(t, database));
  }

  // ── Checks ────────────────────────────────────────────────────────────────

  /** Refuses relations that do not exist or that the rules hide. */
  static void checkNames(AtTable table, List<With> entries, ReadRules rules) {
    for (With entry : entries) {
      Relation relation = table.relationNamed(entry.name());
      if (relation == null || !table.visible(entry.name(), rules)) {
        throw RequestException.unknownRelation(
            entry.name(),
            table.relations().stream()
                .map(Relation::name)
                .filter(name -> table.visible(name, rules))
                .toList());
      }
      checkNames(table.related(relation), entry.with(), rules.related(entry.name()));
    }
  }

  interface Visitor {
    /** {@code path} is that of the relation from the table of the request. */
    void entry(With entry, RowSource source, String path, ReadRules rules);
  }

  /** Calls {@code visit} for each entry, an outer one before those in it. */
  void each(AtTable table, List<With> entries, ReadRules rules, Visitor visit) {
    each(table, entries, "", rules, visit);
  }

  private void each(
      AtTable table, List<With> entries, String prefix, ReadRules rules, Visitor visit) {
    for (With entry : entries) {
      AtTable target = table.related(table.relationNamed(entry.name()));
      ReadRules inside = rules.related(entry.name());
      visit.entry(entry, source(target), prefix + entry.name(), inside);
      each(target, entry.with(), prefix + entry.name() + ".", inside, visit);
    }
  }

  /**
   * What to load for checked names. Refuses everything that cannot be, before any row is read: the
   * answer to a wrong request does not depend on the rows there are.
   */
  List<Load> plan(AtTable table, List<With> entries, ReadRules rules) {
    List<Runnable> checks = new ArrayList<>();
    for (With entry : entries) {
      checks.add(() -> check(table, entry));
    }
    checks.forEach(Runnable::run);
    List<Load> out = new ArrayList<>();
    for (With entry : entries) {
      Relation relation = table.relationNamed(entry.name());
      RowSource source = source(table.related(relation));
      ReadRules inside = rules.related(entry.name());
      Map<String, Object> controls = entry.controls();
      out.add(
          new Load(
              relation,
              source,
              both(relation.filter(), entry.filter()),
              source.sorting.orderBy(controls),
              entry.limit(),
              entry.skip(),
              source.selection.related(controls.get("$select"), relation.remote(), inside),
              inside,
              plan(source.table, entry.with(), inside)));
    }
    return out;
  }

  /** {@link #plan} for the application itself: whole rows, with what clients never get. */
  List<Load> whole(AtTable table, List<With> entries) {
    return plan(table, entries, ReadRules.ALL).stream().map(RelationReader::whole).toList();
  }

  private static Load whole(Load load) {
    return new Load(
        load.relation, load.source, load.filter, load.order, load.limit, load.skip,
        List.copyOf(load.source.table.columns().values()), load.rules,
        load.with.stream().map(RelationReader::whole).toList());
  }

  private void check(AtTable table, With entry) {
    Relation relation = table.relationNamed(entry.name());
    RowSource source = source(table.related(relation));
    String problem = FieldCipher.problem(source.table, database);
    if (problem != null) {
      throw RequestException.unsupported("$with", problem);
    }
    // (documents come with what they are joined by, asked for or not)
    boolean kept = table.dialect().documents() && !table.primaryKey().isEmpty();
    if (!kept && entry.controls().get("$select") instanceof Map<?, ?> flags) {
      for (String key : relation.remote()) {
        if (Long.valueOf(0).equals(flags.get(key))) {
          throw RequestException.invalidQuery(
              entry.name() + "." + key,
              "Cannot exclude \"" + key + "\" from the $select of \"" + entry.name()
                  + "\" in $with — the relation is joined by it");
        }
      }
    }
    source.gate.related(entry.filter(), entry.controls());
  }

  /** The columns of a table its relations are joined by. */
  static List<AtColumn> keys(AtTable table, List<Load> loads) {
    if (loads.isEmpty()) {
      return List.of();
    }
    Set<AtColumn> out = new LinkedHashSet<>();
    loads.forEach(load -> out.addAll(table.columns(load.relation.local())));
    return List.copyOf(out);
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /** Puts the related rows into rows read with the {@link #keys}. */
  void load(Found parents, List<Load> loads) {
    if (parents.rows().isEmpty()) {
      return;
    }
    for (Load load : loads) {
      Relation relation = load.relation;
      List<List<Object>> keys = keysOf(parents, relation.local());
      Map<List<Object>, List<Map<String, Object>>> related =
          keys.stream().allMatch(key -> key == null)
              ? Map.of()
              : relation.via() == null ? joined(keys, load) : connected(keys, load, parents.table());
      for (int i = 0; i < keys.size(); i++) {
        List<Map<String, Object>> found = keys.get(i) == null ? null : related.get(keys.get(i));
        Object value =
            relation.many()
                ? found == null ? List.of() : found
                : found == null ? null : found.get(0);
        parents.rows().get(i).put(relation.name(), value);
      }
    }
  }

  private static List<List<Object>> keysOf(Found found, List<String> fields) {
    int[] at = found.at(found.table().columns(fields));
    List<List<Object>> out = new ArrayList<>(found.rows().size());
    for (int i = 0; i < found.rows().size(); i++) {
      out.add(found.key(at, i));
    }
    return out;
  }

  private static List<List<Object>> distinct(List<List<Object>> keys) {
    Set<List<Object>> out = new LinkedHashSet<>(keys);
    out.remove(null);
    return List.copyOf(out);
  }

  /** The rows of one side that hold the key of a row of the other, by that key. */
  private Map<List<Object>, List<Map<String, Object>>> joined(List<List<Object>> keys, Load load) {
    RowSource source = load.source;
    List<AtColumn> remote = source.table.columns(load.relation.remote());
    Condition where = where(remote, distinct(keys), load);
    List<AtColumn> also = new ArrayList<>(remote);
    also.addAll(keys(source.table, load.with));
    Found found =
        load.limit == null && load.skip == null
            ? source.find(load.shown, also, where, load.order, null, null)
            : source.findOfEach(
                remote, load.shown, also, where, load.order, load.limit, load.skip);
    load(found, load.with);
    Map<List<Object>, List<Map<String, Object>>> out = new HashMap<>();
    int[] at = found.at(remote);
    for (int i = 0; i < found.rows().size(); i++) {
      out.computeIfAbsent(found.key(at, i), k -> new ArrayList<>()).add(found.rows().get(i));
    }
    return out;
  }

  /**
   * The rows another table connects with, by the key of the row they are connected to. They come in
   * the order asked for, else in that of the connecting rows.
   */
  private Map<List<Object>, List<Map<String, Object>>> connected(
      List<List<Object>> keys, Load load, AtTable table) {
    Via via = load.relation.via();
    AtTable between = table.between(load.relation);
    List<AtColumn> here = between.columns(via.local());
    List<AtColumn> there = between.columns(via.remote());
    List<AtColumn> both = new ArrayList<>(here);
    both.addAll(there);
    Found links =
        source(between)
            .find(
                List.of(),
                both,
                source(between)
                    .matching(here, distinct(keys))
                    .and(source(between).where(via.filter(), ReadRules.ALL, null)),
                List.of(),
                null,
                null);
    List<List<Object>> from = keysOf(links, via.local());
    List<List<Object>> to = keysOf(links, via.remote());
    List<List<Object>> wanted = distinct(to);
    if (wanted.isEmpty()) {
      return Map.of();
    }
    RowSource source = load.source;
    List<AtColumn> remote = source.table.columns(load.relation.remote());
    List<AtColumn> also = new ArrayList<>(remote);
    also.addAll(keys(source.table, load.with));
    Found found =
        source.find(load.shown, also, where(remote, wanted, load), load.order, null, null);
    Map<List<Object>, List<Integer>> groups =
        load.order.isEmpty()
            ? inOrderOfLinks(from, to, keysOf(found, load.relation.remote()))
            : inOrderOfRows(from, to, keysOf(found, load.relation.remote()));
    if (load.limit != null || load.skip != null) {
      groups.replaceAll((key, rows) -> page(rows, load));
    }
    if (!load.with.isEmpty()) {
      Set<Integer> kept = new java.util.TreeSet<>();
      groups.values().forEach(kept::addAll);
      load(found.only(List.copyOf(kept)), load.with);
    }
    Map<List<Object>, List<Map<String, Object>>> out = new HashMap<>();
    groups.forEach(
        (key, rows) -> {
          if (!rows.isEmpty()) {
            out.put(key, rows.stream().map(found.rows()::get).toList());
          }
        });
    return out;
  }

  private static List<Integer> page(List<Integer> rows, Load load) {
    int start = (int) Math.min(rows.size(), load.skip == null ? 0 : load.skip);
    int size = (int) Math.min(rows.size() - start, load.limit == null ? rows.size() : load.limit);
    return rows.subList(start, start + size);
  }

  private static Map<List<Object>, List<Integer>> inOrderOfLinks(
      List<List<Object>> from, List<List<Object>> to, List<List<Object>> found) {
    Map<List<Object>, Integer> rows = new HashMap<>();
    for (int i = 0; i < found.size(); i++) {
      rows.putIfAbsent(found.get(i), i);
    }
    Map<List<Object>, List<Integer>> out = new HashMap<>();
    for (int i = 0; i < from.size(); i++) {
      Integer row = to.get(i) == null ? null : rows.get(to.get(i));
      if (row != null && from.get(i) != null) {
        out.computeIfAbsent(from.get(i), k -> new ArrayList<>()).add(row);
      }
    }
    return out;
  }

  private static Map<List<Object>, List<Integer>> inOrderOfRows(
      List<List<Object>> from, List<List<Object>> to, List<List<Object>> found) {
    Map<List<Object>, List<List<Object>>> links = new HashMap<>();
    for (int i = 0; i < from.size(); i++) {
      if (from.get(i) != null) {
        links.computeIfAbsent(to.get(i), k -> new ArrayList<>()).add(from.get(i));
      }
    }
    Map<List<Object>, List<Integer>> out = new HashMap<>();
    for (int i = 0; i < found.size(); i++) {
      for (List<Object> key : links.getOrDefault(found.get(i), List.of())) {
        out.computeIfAbsent(key, k -> new ArrayList<>()).add(i);
      }
    }
    return out;
  }

  private static Condition where(List<AtColumn> remote, List<List<Object>> keys, Load load) {
    return load.source
        .matching(remote, keys)
        .and(load.source.where(load.filter, load.rules));
  }

  private static Map<String, Object> both(Map<String, Object> one, Map<String, Object> other) {
    if (one == null || other.isEmpty()) {
      return one == null ? other : one;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("$and", List.of(one, other));
    return out;
  }
}
