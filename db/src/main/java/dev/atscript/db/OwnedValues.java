package dev.atscript.db;

import dev.atscript.db.AtTable.Relation;
import dev.atscript.db.RowOwner.Field;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The owner in the rows of a write: filled in where a row does not name it, and refused where it names
 * another one. What reaches the database {@link OwnedStore} checks once more.
 */
final class OwnedValues {
  private final AtTable table;
  private final Supplier<RowOwner> owner;
  private final List<Field> fields;

  OwnedValues(AtTable table, Supplier<RowOwner> owner) {
    this.table = table;
    this.owner = owner;
    this.fields =
        table.ownership() == null || table.ownership().fields() == null
            ? List.of()
            : table.ownership().fields();
  }

  /** Whether rows are written for one owner, who need not be named in them. */
  static boolean bound(Supplier<RowOwner> owner) {
    RowOwner now = owner.get();
    return now != null && !now.all();
  }

  /** Whether each row gets this field from its owner. */
  boolean gives(String path) {
    return !fields.isEmpty() && RowOwner.held(table, owner).containsKey(path);
  }

  /**
   * Fills the owner into rows, and into rows they refer to by it. A patch gets none: it never changes
   * whose a row is.
   */
  void fill(List<Map<String, Object>> rows, boolean patch) {
    if (fields.isEmpty()) {
      return;
    }
    Map<String, Object> held = RowOwner.held(table, owner);
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> row = rows.get(i);
      String at = rows.size() > 1 ? "[" + i + "]." : "";
      for (Field field : fields) {
        if (held.isEmpty()) {
          Object named = patch ? null : RowOwner.stored(table, field, row.get(field.path()));
          if (named != null && !RowOwner.names(named)) {
            throw RequestException.nobody(at, field.path());
          }
          continue;
        }
        Object value = held.get(field.path());
        if (!row.containsKey(field.path())) {
          if (!patch) {
            row.put(field.path(), value);
          }
        } else if (!value.equals(RowOwner.stored(table, field, row.get(field.path())))) {
          throw RequestException.otherOwner(at, field.path());
        }
        for (Relation relation : table.relations()) {
          int part = RelatedEntries.to(relation) ? relation.local().indexOf(field.path()) : -1;
          Map<String, Object> parent = part < 0 ? null : RelatedEntries.target(row, relation);
          if (parent != null) {
            parent(row, at, relation, relation.remote().get(part), parent, field, value, patch);
          }
        }
      }
    }
  }

  /** A row referred to by the owner is written before this one: it must be that of the owner. */
  private void parent(
      Map<String, Object> row, String at, Relation relation, String key,
      Map<String, Object> parent, Field field, Object value, boolean patch) {
    if (!parent.containsKey(key)) {
      if (patch) {
        return;
      }
      // (one without an owner itself would be a new owner)
      RowOwner.Ownership target = table.related(relation).ownership();
      if (target != null
          && target.fields() != null
          && target.fields().contains(new Field(field.name(), key))) {
        Map<String, Object> filled = new LinkedHashMap<>(parent);
        filled.put(key, value);
        row.put(relation.name(), filled);
        return;
      }
    }
    if (!value.equals(RowOwner.stored(table, field, parent.get(key)))) {
      throw RequestException.otherOwner(at, relation.name() + "." + key);
    }
  }

  /** Takes the owner out of a change of many rows; one of the rows of all owners must not name it. */
  void drop(Map<String, Object> patch) {
    boolean all = !fields.isEmpty() && RowOwner.held(table, owner).isEmpty();
    for (Field field : fields) {
      if (all && patch.containsKey(field.path())) {
        throw RequestException.otherOwner("", field.path());
      }
      patch.remove(field.path());
    }
  }

  /** Takes the owner out of a patch of one row. */
  void leaveOut(Map<String, Object> patch) {
    fields.forEach(field -> patch.remove(field.path()));
  }

  /** A row with the owner where it names none: a key the owner is a part of is whole without it. */
  Map<String, Object> whole(Map<String, Object> row) {
    if (fields.isEmpty()) {
      return row;
    }
    Map<String, Object> held = RowOwner.held(table, owner);
    if (row.keySet().containsAll(held.keySet())) {
      return row;
    }
    Map<String, Object> out = new LinkedHashMap<>(row);
    held.forEach(out::putIfAbsent);
    return out;
  }

  /**
   * The filter for a stored row among those of all owners, with the owner {@code row} names: no write
   * moves a row, so one that names the wrong owner finds none.
   */
  Map<String, Object> named(Map<String, Object> key, Map<String, Object> row) {
    if (fields.isEmpty() || !RowOwner.held(table, owner).isEmpty()) {
      return key;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (Field field : fields) {
      if (!row.containsKey(field.path())) {
        continue;
      }
      Object value = row.get(field.path());
      if (value == null || value instanceof Map || value instanceof List) {
        throw RequestException.otherOwner("", field.path());
      }
      if (!RowOwner.names(value)) {
        throw RequestException.nobody("", field.path());
      }
      out.put(field.path(), value);
    }
    out.putAll(key);
    return out;
  }
}
