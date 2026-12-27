package dev.atscript.arbac;

import dev.atscript.db.AtTable;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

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

  /**
   * Of objects a value of {@link Scope#set} is written into, the fields the client may write but did
   * not send: those to keep, as it left out the object, and those that are to be gone.
   */
  private final Set<String> unsent = new LinkedHashSet<>();

  private final Set<String> cleared = new HashSet<>();

  /** Whether the application says what is written: the grant is about which rows only. */
  private final boolean own;

  /** What the request may read, or null for nothing. */
  private final Supplier<ReadRules> shown;

  /**
   * @param shown what the request may read, or null where the application says what is written
   */
  GrantedWrites(
      AtTable view, Grant grant, Permissions<?> permissions, Supplier<ReadRules> shown) {
    this.own = shown == null;
    this.shown = shown;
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

  /** (a grant to write says nothing of what may be read) */
  @Override
  public boolean reads(String path, ReadRules written) {
    ReadRules readable = shown.get();
    return readable != null && readable.visible(path);
  }

  // ── What clients send ─────────────────────────────────────────────────────

  @Override
  public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
    nested(table, "", row);
    if (action != WriteAction.UPDATE) {
      links(action, row);
    }
    if (own) {
      return row;
    }
    if (action == WriteAction.REPLACE) {
      unsent(row);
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
  private void links(WriteAction action, Map<String, Object> row) {
    Set<String> writes = own ? null : grant.writes();
    if (writes != null && action == WriteAction.REPLACE) {
      // (the related rows are replaced too: what may not be written of them would be lost)
      for (AtTable.Relation relation : table.relations()) {
        if (row.containsKey(relation.name()) && !writes.contains(relation.name())) {
          throw refused(relation.name());
        }
      }
    }
    for (AtTable.Relation relation : table.relations()) {
      if (!relation.direction().equals("to") || !(row.get(relation.name()) instanceof Map)) {
        continue;
      }
      for (String field : relation.local()) {
        if (!own
            && (Projection.covers(grant.set().keySet(), field)
                || writes != null
                    && !Projection.covers(writes, field)
                    && !(action == WriteAction.INSERT
                        && Permissions.identifiers(table).contains(field)))) {
          throw refused(relation.name());
        }
      }
      if (checked().contains(relation.local().get(0))) {
        linked.add(relation.name());
      }
    }
  }

  /** What may not be written, and has no value of its own: of an object the fields that may not. */
  @Override
  public Set<String> kept() {
    if (own || grant.writes() == null) {
      return Set.of();
    }
    for (String path : unsent) {
      if (cleared.contains(path)) {
        throw RequestException.refused(
            400,
            "Bad Request",
            "Some rows leave out the whole object around \"" + path + "\", others only \"" + path
                + "\": send them in separate requests",
            "ARBAC_MIXED_REPLACE",
            Map.of("params", Map.of("field", path)));
      }
    }
    Set<String> written = new HashSet<>(grant.writes());
    written.addAll(grant.set().keySet());
    Set<String> tops = new HashSet<>();
    for (String path : table.columns().keySet()) {
      int dot = path.indexOf('.');
      tops.add(dot < 0 ? path : path.substring(0, dot));
    }
    Set<String> out = new HashSet<>(unsent);
    tops.forEach(name -> kept(name, written, out));
    return out;
  }

  private void kept(String path, Set<String> written, Set<String> out) {
    if (Projection.covers(written, path)) {
      return;
    }
    List<String> parts =
        written.stream().anyMatch(one -> Projection.inside(one, path))
            ? table.partsOf(path)
            : List.of();
    if (parts.isEmpty()) {
      out.add(path);
    } else {
      parts.forEach(name -> kept(path + "." + name, written, out));
    }
  }

  /**
   * An object the client leaves out is kept, also one a value is written into; the fields it may write
   * have to be named then, as the object is in the row.
   */
  private void unsent(Map<String, Object> row) {
    if (grant.writes() == null) {
      return;
    }
    Set<String> never = table.neverSet(WriteAction.REPLACE);
    Set<String> values = new HashSet<>();
    Set<String> tops = new LinkedHashSet<>();
    for (String path : grant.set().keySet()) {
      int dot = path.indexOf('.');
      if (dot > 0 && !Projection.covers(never, path)) {
        values.add(path);
        tops.add(path.substring(0, dot));
      }
    }
    tops.forEach(name -> unsent(name, values, row.containsKey(name), row.get(name), false));
  }

  private void unsent(String path, Set<String> values, boolean there, Object value, boolean out) {
    if (values.contains(path)) {
      return;
    }
    boolean may = Projection.covers(grant.writes(), path);
    if (values.stream().noneMatch(one -> Projection.inside(one, path))) {
      if ((may ? !there : !(value instanceof Map)) && writes(path)) {
        (out ? unsent : cleared).add(path);
      }
      return;
    }
    for (String name : table.partsOf(path)) {
      Map<?, ?> sent = value instanceof Map<?, ?> object ? object : Map.of();
      unsent(
          path + "." + name,
          values,
          sent.containsKey(name),
          sent.get(name),
          out || !may && !(value instanceof Map));
    }
  }

  /** Whether all of a field may be written. */
  private boolean writes(String path) {
    if (Projection.covers(grant.writes(), path)) {
      return true;
    }
    List<String> parts = table.partsOf(path);
    return !parts.isEmpty() && parts.stream().allMatch(name -> writes(path + "." + name));
  }

  /** The fields that say which row a body is about, as the writer reads it. */
  private List<String> locating(Map<String, Object> row) {
    List<AtTable.RowId> ids = new ArrayList<>(table.openIds());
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
   * A row with some of its fields. Of an object that is stored as a whole nothing is kept unless all of
   * it may be written: the rest would be lost.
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
            // (an empty object in a replaced row clears what may be written of it)
            if (!inside.isEmpty() || action == WriteAction.REPLACE) {
              out.put(name, inside);
            }
          }
        });
    return out;
  }

  /** Whether some fields of an object can be written, and the others stay. */
  private boolean inPart(String path, WriteAction action) {
    return switch (action) {
      case INSERT -> true;
      case UPDATE -> table.merges(path) || related(path);
      default ->
          grant.writes() == null
              || Projection.covers(grant.writes(), path)
              || !table.partsOf(path).isEmpty();
    };
  }

  private boolean related(String path) {
    return path.indexOf('.') < 0 && table.relation(path) != null;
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
    if (!object && !inPart(prefix + name, action)) {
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
        // (nor can a row without a key be looked at afterwards)
        boolean last = writing.ignoresConflicts() || table.insertOnly();
        if (Boolean.FALSE.equals(meets) || meets == null && last) {
          throw outside();
        }
      }
    };
  }

  @Override
  public Check check() {
    return grant.check() == null && linked.isEmpty() || table.insertOnly()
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
      if (checked.contains(referred.fields().get(0))
          && !within(referred)
          && !(mayKeep(writing, referred.fields()) && within(referred.changed()))) {
        throw outside(referred.fields());
      }
    }
  }

  /** Whether the user can read all that is referred to. */
  private boolean within(Referred referred) {
    if (referred.count() == 0) {
      return true;
    }
    Grant readable = referred.table() == null ? null : permissions.readable(referred.table());
    return readable != null
        && referred.matching(readable.filter() == null ? Map.of() : readable.filter())
            == referred.count();
  }

  /**
   * Whether a reference may be sent as it is stored, though the row it leads to is out of reach: a form
   * sends the whole record. Only to someone who can read it in all the rows of the write, whatever these
   * set, or the answer would tell whether a guess is right.
   */
  private boolean mayKeep(Writing writing, List<String> reference) {
    Grant readable = writing.targets() == 0 ? null : permissions.readable(view);
    return readable != null
        && reference.stream().allMatch(new GrantedReads(view, readable, permissions)::visible)
        && writing.matching(readable.filter() == null ? Map.of() : readable.filter())
            == writing.targets();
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
