package dev.atscript.arbac;

import dev.atscript.db.AtTable;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** What a grant lets clients store in a table. */
final class GrantedWrites implements WriteRules {
  private final AtTable view;

  /** The one that is written: that of a view, if it is one. */
  private final AtTable table;

  private final Grant grant;
  private final Permissions<?> permissions;
  private final ReadRules reads;

  /** Relations to one row whose key a row inside the written ones sets, where it is to be checked. */
  private final Set<String> linked = ConcurrentHashMap.newKeySet();

  /** Whether the application says what is written: the grant is about which rows only. */
  private final boolean own;

  GrantedWrites(AtTable view, Grant grant, Permissions<?> permissions) {
    this(view, grant, permissions, false);
  }

  GrantedWrites(AtTable view, Grant grant, Permissions<?> permissions, boolean own) {
    this.own = own;
    this.view = view;
    this.table = view.entry() == null ? view : view.entry();
    this.grant = grant;
    this.permissions = permissions;
    this.reads = new GrantedReads(view, grant, permissions);
  }

  /** (which fields clients may write is said by itself) */
  @Override
  public boolean takesHidden() {
    return true;
  }

  // ── What clients send ─────────────────────────────────────────────────────

  @Override
  public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
    nested(table, "", row);
    if (action != WriteAction.UPDATE) {
      links(row);
    }
    if (own) {
      return row;
    }
    Map<String, Object> out = row;
    if (grant.writes() != null) {
      Set<String> kept = new HashSet<>(grant.writes());
      if (table.versionColumn() != null) {
        kept.add(table.versionColumn());
        kept.add("$cas");
      }
      kept.addAll(
          action == WriteAction.INSERT ? Permissions.identifiers(table) : locating(row));
      out = only(row, kept, "", action);
    }
    Set<String> never = table.neverSet(action);
    for (Map.Entry<String, Object> one : grant.set().entrySet()) {
      if (!Projection.covers(never, one.getKey())) {
        out = with(out, one.getKey(), one.getValue(), "", action);
      }
    }
    return out;
  }

  /** Refuses rows inside others, at any depth, unless the path of relations to them is allowed. */
  private void nested(AtTable at, String prefix, Map<?, ?> row) {
    row.forEach(
        (key, value) -> {
          String name = (String) key;
          int dot = name.indexOf('.');
          AtTable.Relation relation = at.relation(dot < 0 ? name : name.substring(0, dot));
          if (relation == null) {
            return;
          }
          String path = prefix + relation.name();
          if (!grant.nestedWrites().contains(path)) {
            throw refused(path);
          }
          AtTable target = at.related(relation);
          if (dot > 0) {
            nested(target, path + ".", Map.of(name.substring(dot + 1), ""));
          } else {
            inside(target, path + ".", value);
          }
        });
  }

  /** (a list, one row, or operators with lists) */
  private void inside(AtTable target, String prefix, Object value) {
    if (value instanceof List<?> rows) {
      rows.forEach(row -> inside(target, prefix, row));
    } else if (value instanceof Map<?, ?> row) {
      nested(target, prefix, row);
      row.forEach(
          (name, rows) -> {
            if (((String) name).startsWith("$")) {
              inside(target, prefix, rows);
            }
          });
    }
  }

  private static RequestException refused(String path) {
    return RequestException.forbidden(
        "Nested writes through \"" + path + "\" are not allowed",
        "ARBAC_NESTED_WRITE_NOT_ALLOWED",
        Map.of("relation", path));
  }

  /** A row that a new or a replaced one refers to writes the field it is referred to by. */
  private void links(Map<String, Object> row) {
    for (AtTable.Relation relation : table.relations()) {
      if (!relation.direction().equals("to") || row.get(relation.name()) == null) {
        continue;
      }
      for (String field : relation.local()) {
        if (!own
            && (Projection.covers(grant.set().keySet(), field)
                || grant.writes() != null && !Projection.covers(grant.writes(), field))) {
          throw refused(relation.name());
        }
      }
      if (checked().contains(relation.local().get(0))) {
        linked.add(relation.name());
      }
    }
  }

  /** (an object that may be written in part stays as a whole: what was left out would be lost) */
  @Override
  public Set<String> kept() {
    if (own || grant.writes() == null) {
      return Set.of();
    }
    Set<String> out = new HashSet<>();
    for (String path : table.columns().keySet()) {
      int dot = path.indexOf('.');
      out.add(dot < 0 ? path : path.substring(0, dot));
    }
    out.removeIf(
        name ->
            name.equals(table.versionColumn())
                || Projection.covers(grant.writes(), name)
                || grant.set().containsKey(name));
    return out;
  }

  /** The fields that say which row a body is about, as the writer reads it. */
  private List<String> locating(Map<String, Object> row) {
    List<AtTable.RowId> ids = new ArrayList<>(table.rowIds());
    ids.sort(
        java.util.Comparator.comparingInt(
            id -> id.primary() ? 0 : id.fields().size() == 1 ? 1 : 2));
    for (AtTable.RowId id : ids) {
      if (id.primary() && row.keySet().containsAll(id.fields())) {
        // (no other key is tried for one that is counted up; one of nulls is none)
        if (id.fields().stream()
            .anyMatch(field -> row.get(field) instanceof Map<?, ?> op && op.size() == 1)) {
          return List.of();
        }
        if (id.fields().stream().anyMatch(field -> row.get(field) != null)) {
          return id.fields();
        }
        continue;
      }
      if ((id.primary() || id.fields().stream().allMatch(reads::visible))
          && id.fields().stream()
              .allMatch(field -> row.get(field) != null && !(row.get(field) instanceof Map))) {
        return id.fields();
      }
    }
    return List.of();
  }

  /**
   * A row with some of its fields. Of an object that is replaced as a whole nothing is kept unless all
   * of it may be written: the rest would be lost.
   */
  private Map<String, Object> only(
      Map<String, Object> row, Set<String> kept, String prefix, WriteAction action) {
    Map<String, Object> out = new LinkedHashMap<>();
    row.forEach(
        (name, value) -> {
          String path = prefix + name;
          if (Projection.covers(kept, path)) {
            out.put(name, value);
          } else if (value instanceof Map<?, ?>
              && kept.stream().anyMatch(one -> Projection.inside(one, path))
              && inPart(path, action)) {
            Map<String, Object> inside =
                only(GrantedReads.object(value), kept, path + ".", action);
            if (!inside.isEmpty()) {
              out.put(name, inside);
            }
          }
        });
    return out;
  }

  /** Whether some fields of an object can be written, and the others stay. */
  private boolean inPart(String path, WriteAction action) {
    return action == WriteAction.INSERT || action == WriteAction.UPDATE && table.merges(path);
  }

  /** A row with a value of the server at {@code path}. */
  private Map<String, Object> with(
      Map<String, Object> row, String path, Object value, String prefix, WriteAction action) {
    Map<String, Object> out = new LinkedHashMap<>(row);
    int dot = path.indexOf('.');
    if (dot < 0) {
      out.put(path, value);
      return out;
    }
    out.remove(path);
    String name = path.substring(0, dot);
    boolean object = row.get(name) instanceof Map;
    if (!object
        && !inPart(prefix + name, action)
        && (action == WriteAction.UPDATE || kept().contains(name))) {
      return out;
    }
    out.put(
        name,
        with(
            object ? GrantedReads.object(row.get(name)) : Map.of(),
            path.substring(dot + 1),
            value,
            prefix + name + ".",
            action));
    return out;
  }

  // ── Before and after the write ────────────────────────────────────────────

  @Override
  public Guard guard() {
    return writing -> {
      if (named(view, grant.filter()) || named(view, grant.check())) {
        throw outside();
      }
      if (grant.filter() != null
          && writing.targets() > 0
          && writing.matching(grant.filter()) < writing.targets()) {
        throw RequestException.notFound();
      }
      references(writing);
      if (!linked.isEmpty() && !writing.undone()) {
        throw outside(table.relation(linked.iterator().next()));
      }
      if (grant.check() != null && writing.action() == WriteAction.INSERT) {
        // (or a row that is refused would tell whether there is one with its key)
        Boolean meets = RowCheck.meet(table, writing.rows(), grant.check());
        if (Boolean.FALSE.equals(meets) || meets == null && writing.ignoresConflicts()) {
          throw outside();
        }
      }
    };
  }

  @Override
  public Check check() {
    return grant.check() == null && linked.isEmpty()
        ? null
        : written -> {
          if (grant.check() != null
              && written.matching(grant.check()) != written.rows().size()) {
            throw outside();
          }
          for (String name : linked) {
            AtTable.Relation relation = table.relation(name);
            Grant readable = permissions.readable(table.related(relation));
            if (readable == null || written.matching(leads(relation, readable)) != written.rows().size()) {
              throw outside(relation);
            }
          }
        };
  }

  /** The condition that a row refers to one within reach, or to none. */
  private static Map<String, Object> leads(AtTable.Relation relation, Grant readable) {
    Map<String, Object> none = new LinkedHashMap<>();
    none.put(relation.local().get(0), null);
    Map<String, Object> within = readable.filter() == null ? Map.of() : readable.filter();
    return Map.of("$or", List.of(none, Map.of(relation.name(), Map.of("$some", within))));
  }

  private static RequestException outside(AtTable.Relation relation) {
    return outside(relation.local());
  }

  private static RequestException outside(List<String> reference) {
    String fields = String.join(", ", reference);
    return RequestException.forbidden(
        "Referenced row \"" + fields + "\" is outside your scope",
        "ARBAC_REFERENCE_OUT_OF_SCOPE",
        Map.of("fields", fields));
  }

  static RequestException outside() {
    return RequestException.forbidden(
        "Row outside your write scope", "ARBAC_ROW_OUT_OF_SCOPE", null);
  }

  /** Whether a condition names a field that only the view has, not the table that is written. */
  static boolean named(AtTable view, Map<String, Object> condition) {
    return view.entry() != null && Conditions.names(condition, view.own());
  }

  private void references(Writing writing) {
    Set<String> checked = checked();
    if (checked.isEmpty()) {
      return;
    }
    for (Referred referred : writing.referred()) {
      if (checked.contains(referred.fields().get(0))) {
        Grant grant = referred.table() == null ? null : permissions.readable(referred.table());
        if (grant == null
            || referred.matching(grant.filter() == null ? Map.of() : grant.filter())
                < referred.count()) {
          throw outside(referred.fields());
        }
      }
    }
  }

  /** The foreign keys that are checked, each by its first field. */
  private Set<String> checked() {
    List<List<String>> keys = table.foreignKeys();
    Set<String> all = new HashSet<>();
    keys.forEach(fields -> all.add(fields.get(0)));
    return grant.refs(
        name -> {
          for (List<String> fields : keys) {
            if (fields.contains(name)) {
              return fields.get(0);
            }
          }
          for (AtTable.Relation relation : table.relations()) {
            if (relation.name().equals(name) && relation.direction().equals("to")) {
              return relation.local().get(0);
            }
          }
          throw new IllegalArgumentException(
              "checkRefs: \"" + name + "\" is no field of " + table.name()
                  + " that refers to rows, and no relation by one");
        },
        all);
  }
}
