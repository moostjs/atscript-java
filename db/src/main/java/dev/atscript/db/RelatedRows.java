package dev.atscript.db;

import static dev.atscript.db.RelatedEntries.alike;
import static dev.atscript.db.RelatedEntries.any;
import static dev.atscript.db.RelatedEntries.carry;
import static dev.atscript.db.RelatedEntries.existing;
import static dev.atscript.db.RelatedEntries.from;
import static dev.atscript.db.RelatedEntries.inside;
import static dev.atscript.db.RelatedEntries.keyed;
import static dev.atscript.db.RelatedEntries.known;
import static dev.atscript.db.RelatedEntries.linked;
import static dev.atscript.db.RelatedEntries.objects;
import static dev.atscript.db.RelatedEntries.only;
import static dev.atscript.db.RelatedEntries.ops;
import static dev.atscript.db.RelatedEntries.parentIs;
import static dev.atscript.db.RelatedEntries.stored;
import static dev.atscript.db.RelatedEntries.target;
import static dev.atscript.db.RelatedEntries.text;
import static dev.atscript.db.RelatedEntries.to;
import static dev.atscript.db.RelatedEntries.together;
import static dev.atscript.db.RelatedEntries.with;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes the rows a client gives inside a row of one table: those it refers to ({@code to}) before
 * it, those that refer to it ({@code from}) and those linked with it ({@code via}) after it. What
 * {@link RelatedChecks} finds wrong is refused before.
 */
final class RelatedRows {
  private final AtTable table;
  private final RowWriters writers;
  private final RelatedChecks checks;

  RelatedRows(AtTable table, RowWriters writers, RelatedChecks checks) {
    this.table = table;
    this.writers = writers;
    this.checks = checks;
  }

  /** What rows that refer to a stored one hold: a field of it. */
  private static Object linkOf(
      AtTable of, Map<String, Object> row, Object id, String field, String relation) {
    List<String> key = of.primaryKey();
    if (key.contains(field)) {
      Object part =
          key.size() == 1 ? id : id instanceof Map<?, ?> parts ? parts.get(field) : null;
      if (part != null) {
        return part;
      }
    }
    return known(row.get(field), relation, field);
  }

  /** Stores the rows referred to, and sets the fields that refer to them. */
  void insertTo(List<Map<String, Object>> rows, Level level) {
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation) || !carry(rows, relation)) {
        continue;
      }
      List<Map<String, Object>> referring = new ArrayList<>();
      List<Map<String, Object>> targets = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        Map<String, Object> target = target(row, relation);
        if (target != null) {
          referring.add(row);
          targets.add(new LinkedHashMap<>(target));
        }
      }
      RowWriter writer = checks.writer(relation, rows);
      if (targets.isEmpty()) {
        continue;
      }
      RowWriter.Stored stored = writer.insertAll(targets, level.below(relation));
      for (int i = 0; i < targets.size(); i++) {
        for (int k = 0; k < relation.local().size(); k++) {
          Object value =
              linkOf(
                  writer.table(),
                  targets.get(i),
                  stored.ids().get(i),
                  relation.remote().get(k),
                  relation.name());
          referring.get(i).put(relation.local().get(k), value);
        }
      }
    }
  }

  /** Stores the rows that refer to those just stored, and links others with them. */
  void insertRest(RowWriter.Stored stored, Level level, RelatedChecks.Plan plan) {
    for (AtTable.Relation relation : table.relations()) {
      if (!from(relation) || !carry(stored.rows(), relation)) {
        continue;
      }
      RowWriter writer = checks.writer(relation, stored.rows());
      List<Map<String, Object>> children = new ArrayList<>();
      for (int i = 0; i < stored.rows().size(); i++) {
        Map<String, Object> row = stored.rows().get(i);
        if (!(row.get(relation.name()) instanceof List<?> list) || list.isEmpty()) {
          continue;
        }
        List<Object> keys = new ArrayList<>();
        for (String field : relation.local()) {
          keys.add(linkOf(table, row, stored.ids().get(i), field, relation.name()));
        }
        for (Object child : list) {
          Map<String, Object> copy = new LinkedHashMap<>(Values.object(child));
          for (int k = 0; k < keys.size(); k++) {
            copy.put(relation.remote().get(k), keys.get(k));
          }
          children.add(copy);
        }
      }
      if (!children.isEmpty()) {
        inside(
            relation.name(), () -> writer.insertAll(children, level.below(relation)));
      }
    }
    for (AtTable.Relation relation : table.relations()) {
      if (to(relation) || from(relation) || !carry(stored.rows(), relation)) {
        continue;
      }
      RowWriter writer = checks.writer(relation, stored.rows());
      List<Object> keys = new ArrayList<>();
      List<List<?>> entries = new ArrayList<>();
      for (int i = 0; i < stored.rows().size(); i++) {
        Map<String, Object> row = stored.rows().get(i);
        if (row.get(relation.name()) instanceof List<?> list && !list.isEmpty()) {
          keys.add(
              linkOf(
                  table, row, stored.ids().get(i), relation.local().get(0), relation.name()));
          entries.add(list);
        }
      }
      link(relation, writer, keys, entries, level, plan);
    }
  }

  /** Links rows, one list for each key: stores the new ones, then all rows in between at once. */
  private void link(
      AtTable.Relation relation,
      RowWriter writer,
      List<Object> keys,
      List<? extends List<?>> lists,
      Level level,
      RelatedChecks.Plan plan) {
    List<String> key = writer.table().primaryKey();
    List<Map<String, Object>> added = new ArrayList<>();
    List<Map<String, Object>> unknown = new ArrayList<>();
    for (List<?> list : lists) {
      for (Map<String, Object> entry : objects(list)) {
        if (!existing(entry, key)) {
          added.add(new LinkedHashMap<>(entry));
        } else if (!plan.links.containsKey(entry)) {
          unknown.add(entry);
        }
      }
    }
    if (!unknown.isEmpty()) {
      checks.findLinks(relation, writer, unknown, level, plan);
    }
    RowWriter.Stored stored =
        added.isEmpty() ? null : writer.insertAll(added, level.below(relation));
    String here = relation.via().local().get(0);
    String there = relation.via().remote().get(0);
    List<Map<String, Object>> between = new ArrayList<>();
    int next = 0;
    for (int i = 0; i < keys.size(); i++) {
      List<Object> values = new ArrayList<>();
      int made = 0;
      for (Map<String, Object> entry : objects(lists.get(i))) {
        if (existing(entry, key)) {
          values.add(plan.links.get(entry));
        } else {
          made++;
        }
      }
      for (; made > 0; made--, next++) {
        values.add(
            linkOf(
                writer.table(),
                added.get(next),
                stored.ids().get(next),
                relation.remote().get(0),
                relation.name()));
      }
      for (Object value : values) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put(here, keys.get(i));
        row.put(there, value);
        between.add(row);
      }
    }
    if (!between.isEmpty()) {
      writers.of(table.between(relation)).insertAll(between, level.alone());
    }
  }

  /** Replaces the rows referred to, and sets the fields that refer to them. */
  void replaceTo(List<Map<String, Object>> rows, Level level) {
    for (AtTable.Relation relation : table.relations()) {
      if (to(relation)) {
        checks.requireReferredKeys(relation, rows);
      }
    }
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation) || !carry(rows, relation)) {
        continue;
      }
      List<Map<String, Object>> targets = new ArrayList<>();
      for (Map<String, Object> row : rows) {
        Map<String, Object> target = target(row, relation);
        if (target != null) {
          targets.add(new LinkedHashMap<>(target));
          for (int k = 0; k < relation.local().size(); k++) {
            row.put(relation.local().get(k), target.get(relation.remote().get(k)));
          }
        }
      }
      checks.writer(relation, rows).replaceAll(targets, null, null, level.below(relation));
    }
  }

  void patchTo(List<RelatedChecks.Patches> all, boolean[] matched, Level level) {
    for (RelatedChecks.Patches patches : all) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (int i = 0; i < patches.rows().size(); i++) {
        if (matched[patches.index().get(i)]) {
          rows.add(patches.rows().get(i));
        }
      }
      if (!rows.isEmpty()) {
        AtTable.Relation relation = patches.relation();
        RowWriter writer = writers.of(table.related(relation));
        inside(
            relation.name(), () -> writer.updateAll(rows, null, null, level.below(relation)));
      }
    }
  }

  /** Changes the related rows of rows that were replaced or patched. */
  void change(
      List<Map<String, Object>> rows, WriteMode mode, Level level, RelatedChecks.Plan plan) {
    if (checks.key() == null) {
      return;
    }
    for (AtTable.Relation relation : table.relations()) {
      if (from(relation) && carry(rows, relation)) {
        changeFrom(relation, rows, mode, level, plan);
      }
    }
    for (AtTable.Relation relation : table.relations()) {
      if (!to(relation) && !from(relation) && carry(rows, relation)) {
        changeVia(relation, rows, mode, level, plan);
      }
    }
  }

  private void changeFrom(
      AtTable.Relation relation,
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level level,
      RelatedChecks.Plan plan) {
    RowWriter writer = checks.writer(relation, rows);
    if (writer == null) {
      return;
    }
    Level below = level.below(relation);
    String name = relation.name();
    String field = relation.remote().get(0);
    List<String> key = writer.table().primaryKey();
    Set<String> owned = plan.owned.getOrDefault(name, Set.of());
    Map<String, List<Map<String, Object>>> all = children(relation, writer, rows, mode, below);
    for (Map<String, Object> row : rows) {
      if (row.get(name) == null || !row.containsKey(checks.key())) {
        continue;
      }
      Object parent = row.get(checks.key());
      Map<String, List<?>> ops = ops(row.get(name), mode);
      if (ops.containsKey("$replace")) {
        List<Map<String, Object>> there =
            key.isEmpty()
                ? null
                : all != null
                    ? all.get(Values.keyText(parent))
                    : writer.find(key, parentIs(field, parent), below.reads(), false);
        replaceFrom(relation, writer, ops.get("$replace"), parent, there, owned, below);
      }
      if (!objects(ops.get("$remove")).isEmpty()) {
        List<Map<String, Object>> removed = new ArrayList<>();
        for (Map<String, Object> entry : objects(ops.get("$remove"))) {
          removed.add(with(only(entry, key), field, parent));
        }
        inside(name, () -> writer.removeAll(any(removed), below.reads()));
      }
      if (!objects(ops.get("$update")).isEmpty()) {
        List<Map<String, Object>> updated = with(ops.get("$update"), field, parent);
        inside(name, () -> writer.updateAll(updated, field, strict(updated, key, owned), below));
      }
      if (!objects(ops.get("$upsert")).isEmpty()) {
        List<Map<String, Object>> entries = with(ops.get("$upsert"), field, parent);
        Map<Object, Map<String, Object>> stored =
            stored(
                writer,
                entries.stream().filter(entry -> keyed(entry, key)).toList(),
                key,
                parentIs(field, parent),
                below.reads());
        List<Map<String, Object>> updated = new ArrayList<>();
        List<Map<String, Object>> added = new ArrayList<>();
        entries.forEach(entry -> (stored.containsKey(entry) ? updated : added).add(entry));
        if (!updated.isEmpty()) {
          inside(name, () -> writer.updateAll(updated, field, strict(updated, key, owned), below));
        }
        if (!added.isEmpty()) {
          inside(name, () -> writer.insertAll(added, below));
        }
      }
      if (!objects(ops.get("$insert")).isEmpty()) {
        List<Map<String, Object>> added = with(ops.get("$insert"), field, parent);
        inside(name, () -> writer.insertAll(added, below));
      }
    }
  }

  /**
   * The keys of the rows that refer to several ones, read at once, by the key they refer to. Null
   * when they are to be read one by one: the changes for one row could add rows to another, or the
   * database could take two keys for the same.
   */
  private Map<String, List<Map<String, Object>>> children(
      AtTable.Relation relation,
      RowWriter writer,
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level below) {
    Set<String> parents = new HashSet<>();
    Map<String, List<Map<String, Object>>> out = new HashMap<>();
    List<Object> replaced = new ArrayList<>();
    for (Map<String, Object> row : rows) {
      Object parent = row.get(checks.key());
      if (row.get(relation.name()) == null || parent == null) {
        continue;
      }
      if (!(parent instanceof Number n) || !Numbers.isIntegral(n)
          || !parents.add(Values.keyText(parent))) {
        return null;
      }
      Map<String, List<?>> ops = ops(row.get(relation.name()), mode);
      if (ops.containsKey("$replace")) {
        replaced.add(parent);
        out.put(Values.keyText(parent), new ArrayList<>());
      }
      for (List<?> entries : ops.values()) {
        if (writer.checks().in(objects(entries))) {
          return null;
        }
      }
    }
    List<String> key = writer.table().primaryKey();
    if (replaced.size() < 2 || key.isEmpty()) {
      return null;
    }
    String field = relation.remote().get(0);
    Map<String, Object> filter = Map.of(field, Map.of("$in", replaced));
    for (Map<String, Object> child :
        writer.find(together(key, field), filter, below.reads(), false)) {
      List<Map<String, Object>> of = out.get(Values.keyText(child.get(field)));
      if (of == null) {
        return null;
      }
      of.add(only(child, key));
    }
    return out;
  }

  /** Whether each row must still be there: it was when the request was checked. */
  private static boolean[] strict(
      List<Map<String, Object>> rows, List<String> key, Set<String> owned) {
    boolean[] out = new boolean[rows.size()];
    for (int i = 0; i < out.length; i++) {
      out[i] = owned.contains(text(rows.get(i), key));
    }
    return out;
  }

  /**
   * The rows given are all there are: others go, known ones are replaced, new ones are stored.
   * {@code there} are the keys of the stored rows, null for a table without keys.
   */
  private void replaceFrom(
      AtTable.Relation relation,
      RowWriter writer,
      List<?> given,
      Object parent,
      List<Map<String, Object>> there,
      Set<String> owned,
      Level below) {
    String name = relation.name();
    String field = relation.remote().get(0);
    List<String> key = writer.table().primaryKey();
    List<Map<String, Object>> keyed = new ArrayList<>();
    List<Map<String, Object>> added = new ArrayList<>();
    for (Map<String, Object> row : with(given, field, parent)) {
      (keyed(row, key) ? keyed : added).add(row);
    }
    Map<String, Object> of = parentIs(field, parent);
    if (there == null) {
      inside(name, () -> writer.removeAll(of, below.reads()));
    } else {
      Set<String> known = new HashSet<>();
      there.forEach(row -> known.add(text(row, key)));
      Map<Object, Map<String, Object>> alike =
          alike(
              writer,
              keyed.stream().filter(row -> !known.contains(text(row, key))).toList(),
              key,
              of,
              below.reads());
      Set<String> kept = new HashSet<>();
      List<Map<String, Object>> replaced = new ArrayList<>();
      for (Map<String, Object> row : keyed) {
        Map<String, Object> stored = known.contains(text(row, key)) ? row : alike.get(row);
        if (stored == null) {
          added.add(row);
        } else {
          kept.add(text(stored, key));
          replaced.add(row);
        }
      }
      List<Map<String, Object>> gone = new ArrayList<>();
      for (Map<String, Object> row : there) {
        if (!kept.contains(text(row, key))) {
          gone.add(with(row, field, parent));
        }
      }
      if (!gone.isEmpty()) {
        inside(name, () -> writer.removeAll(any(gone), below.reads()));
      }
      if (!replaced.isEmpty()) {
        inside(name, () -> writer.replaceAll(replaced, field, strict(replaced, key, owned), below));
      }
    }
    if (!added.isEmpty()) {
      inside(name, () -> writer.insertAll(added, below));
    }
  }

  private void changeVia(
      AtTable.Relation relation,
      List<Map<String, Object>> rows,
      WriteMode mode,
      Level level,
      RelatedChecks.Plan plan) {
    RowWriter writer = checks.writer(relation, rows);
    if (writer == null) {
      return;
    }
    Level below = level.below(relation);
    List<String> key = writer.table().primaryKey();
    for (Map<String, Object> row : rows) {
      if (row.get(relation.name()) == null || !row.containsKey(checks.key())) {
        continue;
      }
      Object parent = row.get(checks.key());
      Map<String, List<?>> ops = ops(row.get(relation.name()), mode);
      if (ops.containsKey("$replace")) {
        unlink(relation, writer, parent, null, below.reads());
        List<Map<String, Object>> replaced = new ArrayList<>();
        for (Map<String, Object> entry : objects(ops.get("$replace"))) {
          if (linked("$replace", entry, key) == WriteMode.REPLACE) {
            replaced.add(new LinkedHashMap<>(entry));
          }
        }
        if (!replaced.isEmpty()) {
          writer.replaceAll(replaced, null, null, below);
        }
        link(relation, writer, List.of(parent), List.of(ops.get("$replace")), level, plan);
      }
      List<Map<String, Object>> removed = objects(ops.get("$remove"));
      if (!removed.isEmpty()) {
        List<Object> targets = new ArrayList<>();
        removed.forEach(entry -> targets.add(entry.get(key.get(0))));
        unlink(relation, writer, parent, targets, below.reads());
      }
      List<Map<String, Object>> updated = new ArrayList<>();
      objects(ops.get("$update")).forEach(entry -> updated.add(new LinkedHashMap<>(entry)));
      if (!updated.isEmpty()) {
        writer.updateAll(updated, null, null, below);
      }
      List<Map<String, Object>> changed = new ArrayList<>();
      List<Map<String, Object>> added = new ArrayList<>();
      for (Map<String, Object> entry : objects(ops.get("$upsert"))) {
        (existing(entry, key) ? changed : added).add(new LinkedHashMap<>(entry));
      }
      if (!changed.isEmpty()) {
        writer.updateAll(changed, null, null, below);
      }
      if (!added.isEmpty()) {
        link(relation, writer, List.of(parent), List.of(added), level, plan);
      }
      if (!objects(ops.get("$insert")).isEmpty()) {
        link(relation, writer, List.of(parent), List.of(ops.get("$insert")), level, plan);
      }
    }
  }

  /** Removes the links of a row, all or those with {@code targets}: but for those it cannot see. */
  private void unlink(
      AtTable.Relation relation,
      RowWriter writer,
      Object parent,
      List<Object> targets,
      ReadRules reads) {
    String here = relation.via().local().get(0);
    String there = relation.via().remote().get(0);
    RowWriter between = writers.of(table.between(relation));
    List<Object> gone = targets;
    if (reads.scope() != null) {
      if (gone == null) {
        gone =
            between.find(List.of(there), parentIs(here, parent), ReadRules.ALL, false).stream()
                .map(row -> row.get(there))
                .toList();
      }
      if (gone.isEmpty()) {
        return;
      }
      String key = writer.table().primaryKey().get(0);
      gone =
          writer.find(List.of(key), Map.of(key, Map.of("$in", gone)), reads, false).stream()
              .map(row -> row.get(key))
              .toList();
      if (gone.isEmpty()) {
        return;
      }
    }
    Map<String, Object> filter = parentIs(here, parent);
    if (gone != null) {
      filter.put(there, gone.size() == 1 ? gone.get(0) : Map.of("$in", gone));
    }
    between.removeAll(filter, ReadRules.ALL);
  }
}
