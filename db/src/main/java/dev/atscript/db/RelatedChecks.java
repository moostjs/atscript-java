package dev.atscript.db;

import static dev.atscript.db.RelatedEntries.any;
import static dev.atscript.db.RelatedEntries.both;
import static dev.atscript.db.RelatedEntries.carry;
import static dev.atscript.db.RelatedEntries.conflict;
import static dev.atscript.db.RelatedEntries.existing;
import static dev.atscript.db.RelatedEntries.from;
import static dev.atscript.db.RelatedEntries.inside;
import static dev.atscript.db.RelatedEntries.keyed;
import static dev.atscript.db.RelatedEntries.known;
import static dev.atscript.db.RelatedEntries.linked;
import static dev.atscript.db.RelatedEntries.objects;
import static dev.atscript.db.RelatedEntries.only;
import static dev.atscript.db.RelatedEntries.ops;
import static dev.atscript.db.RelatedEntries.same;
import static dev.atscript.db.RelatedEntries.sameStored;
import static dev.atscript.db.RelatedEntries.stored;
import static dev.atscript.db.RelatedEntries.target;
import static dev.atscript.db.RelatedEntries.text;
import static dev.atscript.db.RelatedEntries.to;
import static dev.atscript.db.RelatedEntries.together;
import static dev.atscript.db.RelatedEntries.with;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks the related rows inside a row of one table, and finds what their writes need to know:
 * all that can be refused is refused before the first statement, but for what the database refuses.
 */
final class RelatedChecks {
  /** Found out before a write, for the statements after it. */
  static final class Plan {
    /** By relation: the keys of the given rows that are related to the row already. */
    final Map<String, Set<String>> owned = new HashMap<>();
    /** What a row in between holds to link an existing row, by the entry that names it. */
    final Map<Object, Object> links = new IdentityHashMap<>();
  }

  /** The changes of rows referred to; {@code index} is the place of the row that refers to it. */
  record Patches(AtTable.Relation relation, List<Integer> index, List<Map<String, Object>> rows) {}

  /** What a write does with the rows of a relation. */
  private static final class Share {
    final AtTable.Relation relation;
    final List<Map<String, Object>> insert = new ArrayList<>();
    final List<Map<String, Object>> replace = new ArrayList<>();
    final List<Map<String, Object>> patch = new ArrayList<>();

    Share(AtTable.Relation relation) {
      this.relation = relation;
    }

    List<Map<String, Object>> of(WriteMode mode) {
      return switch (mode) {
        case INSERT -> insert;
        case REPLACE -> replace;
        case PATCH -> patch;
      };
    }
  }

  private record Claim(Object parent, Map<String, Object> entry, String op) {}

  private final AtTable table;
  private final RowWriters writers;

  RelatedChecks(AtTable table, RowWriters writers) {
    this.table = table;
    this.writers = writers;
  }

  boolean in(List<Map<String, Object>> rows) {
    return table.relations().stream().anyMatch(relation -> carry(rows, relation));
  }

  /** Whether the row holds a row it refers to. */
  boolean refers(Map<String, Object> row) {
    return table.relations().stream().anyMatch(r -> to(r) && row.get(r.name()) instanceof Map);
  }

  /** Whether the row holds rows that refer to it, or are linked with it. */
  boolean referred(Map<String, Object> row) {
    return table.relations().stream().anyMatch(r -> !to(r) && row.get(r.name()) != null);
  }

  /** Whether the row holds the row that {@code field} refers to: the field is set from it. */
  boolean gives(Map<String, Object> row, String field) {
    return table.relations().stream()
        .anyMatch(r -> to(r) && r.local().contains(field) && row.get(r.name()) instanceof Map);
  }

  /** The writer of a related table; null when it takes no rows and none are given. */
  RowWriter writer(AtTable.Relation relation, List<Map<String, Object>> rows) {
    AtTable target = table.related(relation);
    AtTable between = relation.via() == null ? null : table.between(relation);
    AtTable view = target.view() ? target : between != null && between.view() ? between : null;
    boolean keyless = between != null && target.primaryKey().isEmpty();
    if (view != null || keyless) {
      if (!given(rows, relation)) {
        return null;
      }
      throw RequestException.invalidQuery(
          relation.name(),
          "Cannot write \"" + relation.name() + "\" — "
              + (view == null
                  ? "\"" + target.name() + "\" has no primary key"
                  : "table \"" + view.name() + "\" is not available for writes here"));
    }
    if (between != null
        && (relation.via().local().size() != 1 || relation.via().remote().size() != 1)) {
      throw RequestException.invalidQuery(
          relation.name(),
          "Nested writes to \"" + relation.name() + "\" need single-field junction foreign keys");
    }
    for (AtTable needed : between == null ? List.of(target) : List.of(target, between)) {
      String problem = RowWriter.problem(needed, writers.database);
      if (problem != null) {
        throw RequestException.unsupported(relation.name(), problem);
      }
    }
    return writers.of(target);
  }

  /** Rows of a time series are not a part of a nested write, which is one transaction. */
  private void refuseSeries(AtTable.Relation relation) {
    InsertOnly.check(table.related(relation), InsertOnly.Write.NESTED, relation.name());
    if (relation.via() != null) {
      InsertOnly.check(table.between(relation), InsertOnly.Write.NESTED, relation.name());
    }
  }

  /**
   * Rows that are only inserted are not changed or removed through others either. A list put in
   * place of the stored one counts as removing, whatever is stored.
   */
  private void refuseChanges(Share share, boolean removes) {
    AtTable.Relation relation = share.relation;
    if (!share.replace.isEmpty() || !share.patch.isEmpty() || removes && from(relation)) {
      InsertOnly.check(
          table.related(relation), InsertOnly.Write.NESTED_CHANGE, relation.name());
    }
    if (removes && relation.via() != null) {
      InsertOnly.check(
          table.between(relation), InsertOnly.Write.NESTED_CHANGE, relation.name());
    }
  }

  /** Whether any row is given: an empty list asks for nothing. */
  private static boolean given(List<Map<String, Object>> rows, AtTable.Relation relation) {
    for (Map<String, Object> row : rows) {
      Object value = row.get(relation.name());
      if (value instanceof List<?> list ? !list.isEmpty() : value != null) {
        if (!(value instanceof Map<?, ?> ops)
            || ops.keySet().stream().noneMatch(op -> ((String) op).startsWith("$"))
            || ops.entrySet().stream()
                .anyMatch(
                    op ->
                        ((String) op.getKey()).startsWith("$")
                            && !(op.getValue() instanceof List<?> list && list.isEmpty()))) {
          return true;
        }
      }
    }
    return false;
  }

  /** The one field of the primary key, or null. */
  String key() {
    return table.primaryKey().size() == 1 ? table.primaryKey().get(0) : null;
  }

  /**
   * Refuses links that cannot be made, before anything is written, and finds the existing rows to
   * link with. {@code written} are the tables this request writes to, null for the outermost row:
   * their rows may not be there yet.
   */
  Plan planInsert(List<Map<String, Object>> rows, Level level, Set<AtTable> written) {
    Plan plan = new Plan();
    for (AtTable.Relation relation : table.relations()) {
      if (!carry(rows, relation)) {
        continue;
      }
      if (given(rows, relation)) {
        refuseSeries(relation);
      }
      RowWriter writer = writer(relation, rows);
      if (writer == null) {
        continue;
      }
      String name = relation.name();
      if (to(relation)) {
        for (String field : relation.remote()) {
          if (writer.table().primaryKey().contains(field) || writer.fills(field)) {
            continue;
          }
          for (Map<String, Object> row : rows) {
            Map<String, Object> target = target(row, relation);
            if (target != null) {
              known(target.get(field), name, field);
            }
          }
        }
        continue;
      }
      List<Object> entries = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        if (!(row.get(name) instanceof List<?> list) || list.isEmpty()) {
          continue;
        }
        for (String field : relation.local()) {
          if (!table.primaryKey().contains(field) && !gives(row, field)) {
            known(row.get(field), name, field);
          }
        }
        entries.addAll(list);
      }
      if (!from(relation) && (written == null || !written.contains(writer.table()))) {
        findLinks(relation, writer, entries, level, plan);
      }
    }
    return plan;
  }

  /** Reads what the rows in between hold to link the existing rows among {@code entries}. */
  void findLinks(
      AtTable.Relation relation, RowWriter writer, List<?> entries, Level level, Plan plan) {
    List<String> key = writer.table().primaryKey();
    String field = relation.remote().get(0);
    List<Map<String, Object>> existing =
        objects(entries).stream().filter(entry -> existing(entry, key)).toList();
    Map<Object, Map<String, Object>> stored =
        stored(writer, existing, together(key, field), null, level.below(relation).reads());
    for (Map<String, Object> entry : existing) {
      Map<String, Object> row = stored.get(entry);
      if (row == null) {
        throw RequestException.missingTarget(
            relation.name(), "References a non-existent record in \"" + relation.name() + "\"");
      }
      Object value = known(row.get(field), relation.name(), field);
      Object own = entry.get(field);
      if (own != null
          && !same(own, value)
          && !(own instanceof String
              && writer.count(both(only(row, key), Map.of(field, own))) > 0)) {
        throw RequestException.invalidQuery(
            relation.name() + "." + field,
            "\"" + field + "\" does not match the stored row the entry's key names");
      }
      plan.links.put(entry, value);
    }
  }

  /** A row referred to that is given by its key alone is one there is: the key is taken over. */
  void linkByKey(List<Map<String, Object>> rows) {
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation)) {
        continue;
      }
      for (Map<String, Object> row : rows) {
        Map<String, Object> target = target(row, relation);
        if (target == null
            || target.size() != relation.remote().size()
            || !existing(target, relation.remote())) {
          continue;
        }
        for (int i = 0; i < relation.local().size(); i++) {
          String local = relation.local().get(i);
          Object value = target.get(relation.remote().get(i));
          if (row.get(local) != null && !same(row.get(local), value)) {
            throw RequestException.invalidQuery(
                relation.name(),
                "\"" + relation.name() + "\" and \"" + local + "\" name different parents");
          }
          row.put(local, value);
        }
        row.remove(relation.name());
      }
    }
  }

  /** Any other one would be left over when the row itself is left out. */
  void refuseTo(List<Map<String, Object>> rows) {
    for (AtTable.Relation relation : table.relations()) {
      if (to(relation) && carry(rows, relation)) {
        throw RequestException.invalidQuery(
            relation.name(),
            "onConflict \"ignore\" cannot create a related parent record — insert it first or"
                + " reference it by key");
      }
    }
  }

  /** Rows that refer to this one are changed by its primary key: no other link will do. */
  private void requireKeyLinks(
      AtTable.Relation relation, List<Map<String, Object>> rows) {
    RowWriter writer = writer(relation, rows);
    if (writer == null) {
      return;
    }
    boolean linked = key() != null && relation.local().equals(List.of(key()));
    if (linked && !from(relation)) {
      List<String> key = writer.table().primaryKey();
      linked = key.size() == 1 && relation.remote().equals(key);
    }
    if (!linked) {
      throw RequestException.invalidQuery(
          relation.name(),
          "Replace / patch write \"" + relation.name()
              + "\" only through a single-field foreign key to the primary key");
    }
  }

  /** Checks what related rows are to become of rows as they are given, before anything is written. */
  Plan plan(List<Map<String, Object>> rows, WriteMode mode, Level level) {
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation) && carry(rows, relation)) {
        refuseSeries(relation);
        requireKeyLinks(relation, rows);
      }
    }
    Plan plan = new Plan();
    if (key() == null) {
      return plan;
    }
    boolean updateOnly = false;
    for (AtTable.Relation relation : table.relations()) {
      if (to(relation) || !carry(rows, relation)) {
        continue;
      }
      RowWriter writer = writer(relation, rows);
      if (writer == null) {
        continue;
      }
      if (from(relation)) {
        updateOnly |= !writer.table().writes().updateOnly.isEmpty();
        plan.owned.put(relation.name(), owned(relation, writer, rows, mode, level));
        continue;
      }
      if (mode == WriteMode.PATCH) {
        requireLinked(relation, writer, rows, level);
      }
      List<Object> linking = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        Map<String, List<?>> ops = ops(row.get(relation.name()), mode);
        linking.addAll(ops.getOrDefault("$replace", List.of()));
        linking.addAll(ops.getOrDefault("$insert", List.of()));
      }
      findLinks(relation, writer, linking, level, plan);
    }
    if (updateOnly) {
      shares(rows, mode, plan).forEach(this::requireInsertable);
    }
    return plan;
  }

  private static void requireKeys(
      List<Map<String, Object>> entries, List<String> key, AtTable.Relation relation, String op) {
    for (int i = 0; i < entries.size(); i++) {
      for (String field : key) {
        if (entries.get(i).get(field) == null) {
          String message =
              "Missing primary key field \"" + field + "\" in '" + relation.name() + "' " + op
                  + " entry";
          throw RequestException.invalidQuery(
              relation.name() + "." + op + "[" + i + "]." + field, message);
        }
      }
    }
  }



  /** The keys of the given rows that refer to their row already. One of another row is refused. */
  private Set<String> owned(
      AtTable.Relation relation,
      RowWriter writer,
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level level) {
    List<String> key = writer.table().primaryKey();
    String field = relation.remote().get(0);
    List<Claim> claims = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      if (!row.containsKey(key())) {
        continue;
      }
      Object parent = row.get(key());
      Map<String, List<?>> ops = ops(row.get(relation.name()), mode);
      for (String op : List.of("$replace", "$update", "$upsert")) {
        List<Map<String, Object>> entries = objects(ops.get(op));
        if (op.equals("$update")) {
          requireKeys(entries, key, relation, op);
        }
        String told = mode == WriteMode.REPLACE || op.equals("$replace") ? "replace" : op;
        entries.stream()
            .filter(entry -> keyed(entry, key))
            .forEach(entry -> claims.add(new Claim(parent, entry, told)));
      }
      List<Map<String, Object>> removed = objects(ops.get("$remove"));
      if (!removed.isEmpty() && key.isEmpty()) {
        throw RequestException.unsupported(
            relation.name() + ".$remove",
            "Cannot $remove '" + relation.name()
                + "' entries — the related table has no primary key; send the remaining entries"
                + " with $replace instead");
      }
      requireKeys(removed, key, relation, "$remove");
      removed.forEach(entry -> claims.add(new Claim(parent, entry, "$remove")));
    }
    Set<String> out = new HashSet<>();
    if (claims.isEmpty()) {
      return out;
    }
    Map<Object, Map<String, Object>> stored =
        stored(
            writer,
            claims.stream().map(Claim::entry).toList(),
            together(key, field),
            null,
            level.below(relation).reads());
    for (Claim claim : claims) {
      Map<String, Object> row = stored.get(claim.entry);
      // (a key can name another row itself, where the reference is a part of it)
      boolean elsewhere =
          key.contains(field)
              && (claim.op.equals("$update") || claim.op.equals("$remove"))
              && !same(claim.entry.get(field), claim.parent);
      if (row == null && !elsewhere) {
        continue;
      }
      if (row == null
          || !same(row.get(field), claim.parent)
          && !(claim.parent instanceof String
              && writer.count(both(only(claim.entry, key), Map.of(field, claim.parent))) > 0)) {
        String label =
            String.join(
                ", ", key.stream().map(at -> Values.keyText(claim.entry.get(at))).toList());
        throw conflict(
            relation,
            "Cannot " + claim.op + " '" + relation.name() + "' — record [" + label
                + "] is not a child of this record");
      }
      if (!claim.op.equals("$remove")) {
        out.add(text(claim.entry, key));
      }
    }
    return out;
  }

  /** Only rows linked with the row already are changed through it. */
  private void requireLinked(
      AtTable.Relation relation, RowWriter writer, List<Map<String, Object>> rows, Level level) {
    List<String> key = writer.table().primaryKey();
    String here = relation.via().local().get(0);
    String there = relation.via().remote().get(0);
    List<Claim> claims = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      if (!row.containsKey(key())) {
        continue;
      }
      Map<String, List<?>> ops = ops(row.get(relation.name()), WriteMode.PATCH);
      List<Map<String, Object>> updated = objects(ops.get("$update"));
      requireKeys(updated, key, relation, "$update");
      updated.forEach(entry -> claims.add(new Claim(row.get(key()), entry, "$update")));
      requireKeys(objects(ops.get("$remove")), key, relation, "$remove");
      for (Map<String, Object> entry : objects(ops.get("$upsert"))) {
        if (existing(entry, key)) {
          claims.add(new Claim(row.get(key()), entry, "$upsert"));
        }
      }
    }
    if (claims.isEmpty()) {
      return;
    }
    RowWriter between = writers.of(table.between(relation));
    List<Map<String, Object>> filters = new ArrayList<>();
    for (Claim claim : claims) {
      filters.add(link(here, claim.parent, there, claim.entry.get(key.get(0))));
    }
    Set<String> linked = new HashSet<>();
    List<String> both = List.of(here, there);
    between
        .find(both, any(filters), ReadRules.ALL, false)
        .forEach(row -> linked.add(text(row, both)));
    for (int i = 0; i < claims.size(); i++) {
      Claim claim = claims.get(i);
      Map<String, Object> filter = filters.get(i);
      Object target = claim.entry.get(key.get(0));
      if (linked.contains(text(filter, both))
          || (target instanceof String || claim.parent instanceof String)
              && between.count(filter) > 0) {
        continue;
      }
      throw conflict(
          relation,
          "Cannot " + claim.op + " '" + relation.name() + "' — record [" + Values.keyText(target)
              + "] is not linked to this record (link it with $insert first)");
    }
  }

  private static Map<String, Object> link(String here, Object row, String there, Object target) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put(here, row);
    out.put(there, target);
    return out;
  }

  /** What a write of {@code rows} hands to each related table; without a plan, all keys are known. */
  private List<Share> shares(List<Map<String, Object>> rows, WriteMode mode, Plan plan) {
    List<Share> out = new ArrayList<>();
    for (AtTable.Relation relation : table.relations()) {
      RowWriter writer = carry(rows, relation) ? writer(relation, rows) : null;
      if (writer == null) {
        continue;
      }
      Share share = new Share(relation);
      out.add(share);
      List<String> key = writer.table().primaryKey();
      Set<String> owned = plan == null ? null : plan.owned.getOrDefault(relation.name(), Set.of());
      boolean removes = false;
      for (Map<String, Object> row : rows) {
        if (to(relation)) {
          Map<String, Object> target = target(row, relation);
          if (target != null) {
            share.of(mode).add(target);
          }
          continue;
        }
        Map<String, List<?>> ops = ops(row.get(relation.name()), mode);
        removes |=
            ops.containsKey("$replace") || !ops.getOrDefault("$remove", List.of()).isEmpty();
        for (String op : List.of("$replace", "$insert", "$update", "$upsert")) {
          for (Map<String, Object> entry : objects(ops.get(op))) {
            WriteMode as;
            if (!from(relation)) {
              as = linked(op, entry, key);
            } else if (op.equals("$insert")) {
              as = WriteMode.INSERT;
            } else if (op.equals("$update")) {
              as = WriteMode.PATCH;
            } else if (keyed(entry, key) && (owned == null || owned.contains(text(entry, key)))) {
              as = op.equals("$replace") ? WriteMode.REPLACE : WriteMode.PATCH;
            } else {
              as = WriteMode.INSERT;
            }
            if (as != null) {
              share.of(as).add(entry);
            }
          }
        }
      }
      refuseChanges(share, removes);
    }
    return out;
  }

  /** A row that may say what it refers to only later cannot be stored as a related one. */
  private void requireInsertable(Share share) {
    if (!from(share.relation) || share.insert.isEmpty()) {
      return;
    }
    Set<String> updateOnly = table.related(share.relation).writes().updateOnly;
    for (String field : share.relation.remote()) {
      if (updateOnly.contains(field)) {
        String name = share.relation.name();
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("field", field);
        params.put("write", "insert");
        String message =
            "\"" + name + "\" links by the update-only \"" + field
                + "\" (@db.writable.update) — a nested insert cannot set it";
        throw RequestException.of(
            400, "Bad Request", message, "FIELD_NOT_WRITABLE",
            List.of(RequestException.entry(name, message, "FIELD_NOT_WRITABLE", params)));
      }
    }
  }

  /**
   * The checks of the rows inside {@code rows}, at any depth, before anything is written. {@code
   * inserted}: the rows are new, as they will be stored.
   */
  void check(
      List<Map<String, Object>> rows, WriteMode mode, Level level, Plan plan, boolean whole) {
    if (level.depth() > 0) {
      if (whole) {
        checkChildren(rows, Set.of(table));
      }
      return;
    }
    Set<AtTable> written = new HashSet<>();
    written.add(table);
    collect(rows, mode, level, plan, written);
    checkBelow(rows, mode, level, plan, written, true);
    if (whole) {
      checkChildren(rows, written);
    }
    checkBelow(rows, mode, level, plan, written, false);
  }

  private void collect(
      List<Map<String, Object>> rows, WriteMode mode, Level level, Plan plan, Set<AtTable> out) {
    if (!level.nests()) {
      return;
    }
    for (Share share : shares(rows, mode, plan)) {
      AtTable target = table.related(share.relation);
      for (WriteMode as : WriteMode.values()) {
        if (!share.of(as).isEmpty()) {
          out.add(target);
          writers.of(target).checks().collect(
              share.of(as), as, level.below(share.relation), null, out);
        }
      }
    }
  }

  private void checkBelow(
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level level,
      Plan plan,
      Set<AtTable> written,
      boolean links) {
    for (Share share : shares(rows, mode, plan)) {
      requireInsertable(share);
      RowWriter writer = writers.of(table.related(share.relation));
      Level below = level.below(share.relation);
      List<String> filled = from(share.relation) ? share.relation.remote() : List.of();
      inside(
          share.relation.name(),
          () -> {
            for (WriteMode as : List.of(WriteMode.INSERT, WriteMode.REPLACE, WriteMode.PATCH)) {
              if (!share.of(as).isEmpty()) {
                writer.checkGiven(share.of(as), as, below, filled, written, links);
              }
            }
          });
    }
  }

  /** {@link RowWriter#checkGiven} for the rows inside. */
  void checkGiven(
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level level,
      Set<AtTable> written,
      boolean links) {
    if (mode == WriteMode.INSERT) {
      if (links) {
        planInsert(rows, level, written);
      } else {
        checkChildren(rows, written);
      }
    } else if (links) {
      for (AtTable.Relation relation : table.relations()) {
        if (!carry(rows, relation)) {
          continue;
        }
        if (!to(relation)) {
          refuseSeries(relation);
          requireKeyLinks(relation, rows);
        } else if (mode == WriteMode.REPLACE) {
          requireReferredKeys(relation, rows);
        }
      }
    }
    checkBelow(rows, mode, level, null, written, links);
  }

  /** Validates the rows that refer to new ones, with the keys that are known by now. */
  private void checkChildren(List<Map<String, Object>> rows, Set<AtTable> written) {
    for (AtTable.Relation relation : table.relations()) {
      RowWriter writer =
          from(relation) && carry(rows, relation) ? writer(relation, rows) : null;
      if (writer == null) {
        continue;
      }
      List<Map<String, Object>> children = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        if (!(row.get(relation.name()) instanceof List<?> list)) {
          continue;
        }
        for (Object child : list) {
          Map<String, Object> copy = new LinkedHashMap<>(Values.object(child));
          for (int k = 0; k < relation.local().size(); k++) {
            Object value = row.get(relation.local().get(k));
            if (value == null) {
              copy.remove(relation.remote().get(k));
            } else {
              copy.put(relation.remote().get(k), value);
            }
          }
          children.add(copy);
        }
      }
      if (!children.isEmpty()) {
        inside(relation.name(), () -> writer.checkNew(children, written));
      }
    }
  }

  /**
   * Leaves out what a replace must not write: rows referred to by a row that is not there or was
   * changed, and those that would change a reference that stays as inserted. Tells for each row
   * whether any are left.
   */
  boolean[] keepTo(List<RowWriter.Item> items, List<Map<String, Object>> pinned, AtColumn version) {
    Set<String> createOnly = table.writes().createOnly;
    boolean[] out = new boolean[items.size()];
    for (int i = 0; i < items.size(); i++) {
      Map<String, Object> row = items.get(i).row;
      if (!refers(row)) {
        continue;
      }
      Map<String, Object> stored = pinned.get(i);
      Object expected = items.get(i).expected;
      if (stored == null
          || expected != null && version != null && !same(stored.get(version.path()), expected)) {
        table.relations().stream().filter(RelatedEntries::to).forEach(r -> row.remove(r.name()));
        continue;
      }
      for (AtTable.Relation relation : table.relations()) {
        Map<String, Object> target = to(relation) ? target(row, relation) : null;
        if (target == null
            || relation.local().stream().noneMatch(createOnly::contains)
            || !existing(target, relation.remote())) {
          continue;
        }
        if (namesStored(relation, target, stored)) {
          for (int k = 0; k < relation.local().size(); k++) {
            target.put(relation.remote().get(k), stored.get(relation.local().get(k)));
          }
        } else {
          row.remove(relation.name());
        }
      }
      out[i] = refers(row);
    }
    return out;
  }

  private boolean namesStored(
      AtTable.Relation relation, Map<String, Object> target, Map<String, Object> stored) {
    RowWriter writer = writers.of(table.related(relation));
    for (int k = 0; k < relation.local().size(); k++) {
      String field = relation.remote().get(k);
      if (!sameStored(writer, field, stored.get(relation.local().get(k)), target.get(field))) {
        return false;
      }
    }
    return true;
  }

  /** A row referred to that takes the place of a stored one says which, and what refers to it. */
  void requireReferredKeys(
      AtTable.Relation relation, List<Map<String, Object>> rows) {
    for (Map<String, Object> row : rows) {
      Map<String, Object> target = target(row, relation);
      for (String field : target == null ? List.<String>of() : relation.remote()) {
        if (target.get(field) == null) {
          throw RequestException.invalidQuery(
              relation.name() + "." + field,
              "A replaced \"" + relation.name() + "\" must carry \"" + field
                  + "\" — the foreign key links by it");
        }
      }
      for (String key : target == null ? List.<String>of() : table.related(relation).primaryKey()) {
        if (target.get(key) == null) {
          throw RequestException.invalidQuery(
              relation.name() + "." + key,
              "A replaced \"" + relation.name() + "\" must carry its key \"" + key + "\"");
        }
      }
    }
  }

  /** A row referred to is patched where the stored row refers to: which one that is, is found here. */
  List<Patches> planTo(List<Map<String, Object>> rows, List<Map<String, Object>> pinned) {
    List<Patches> out = new ArrayList<>();
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation) || rows.stream().noneMatch(row -> target(row, relation) != null)) {
        continue;
      }
      RowWriter writer = writer(relation, rows);
      String name = relation.name();
      String local = relation.local().get(0);
      String remote = relation.remote().get(0);
      RequestException none =
          RequestException.missingTarget(
              local,
              "Cannot patch relation '" + name + "' — foreign key '" + local + "' is null");
      if (relation.local().size() != 1) {
        throw RequestException.invalidQuery(
            name,
            "Cannot patch relation '" + name + "' — its foreign key has several fields ("
                + String.join(", ", relation.local()) + "). Patch the row in its own table");
      }
      Patches patches = new Patches(relation, new ArrayList<>(), new ArrayList<>());
      for (int i = 0; i < rows.size(); i++) {
        Map<String, Object> row = rows.get(i);
        Map<String, Object> target = target(row, relation);
        if (target == null || pinned.get(i) == null) {
          continue;
        }
        Object stored = pinned.get(i).get(local);
        if (row.containsKey(local) && !unchanged(writer, remote, stored, row.get(local))) {
          throw RequestException.invalidQuery(
              local,
              "Cannot change '" + local + "' and patch relation '" + name
                  + "' in one payload — the nested patch targets the currently referenced record");
        }
        if (stored == null) {
          throw none;
        }
        if (target.containsKey(remote)
            && !unchanged(writer, remote, stored, target.get(remote))) {
          throw RequestException.invalidQuery(
              name + "." + remote,
              "Cannot patch relation '" + name + "' — '" + remote
                  + "' does not match the currently referenced record");
        }
        patches.index.add(i);
        patches.rows.add(with(target, remote, stored));
      }
      if (!patches.rows.isEmpty()) {
        out.add(patches);
      }
    }
    return out;
  }

  private static boolean unchanged(RowWriter writer, String field, Object stored, Object given) {
    return stored == null && given == null || sameStored(writer, field, stored, given);
  }
}
