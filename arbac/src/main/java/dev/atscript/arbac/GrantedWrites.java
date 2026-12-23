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

/** What a grant lets clients store in a table. */
final class GrantedWrites implements WriteRules {
  private final AtTable view;

  /** The one that is written: that of a view, if it is one. */
  private final AtTable table;

  private final Grant grant;
  private final Permissions<?> permissions;
  private final ReadRules reads;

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
    for (String name : row.keySet()) {
      int dot = name.indexOf('.');
      String relation = dot < 0 ? name : name.substring(0, dot);
      if (table.relation(relation) != null && !grant.nestedWrites().contains(relation)) {
        throw RequestException.forbidden(
            "Nested writes through \"" + relation + "\" are not allowed",
            "ARBAC_NESTED_WRITE_NOT_ALLOWED",
            Map.of("relation", relation));
      }
    }
    if (own) {
      return row;
    }
    boolean patch = action == WriteAction.UPDATE;
    Map<String, Object> out = row;
    if (grant.writes() != null) {
      Set<String> kept = new HashSet<>(grant.writes());
      if (table.versionColumn() != null) {
        kept.add(table.versionColumn());
        kept.add("$cas");
      }
      kept.addAll(
          action == WriteAction.INSERT ? Permissions.identifiers(table) : locating(row));
      out = only(row, kept, "", patch);
    }
    Set<String> never = table.neverSet(action);
    for (Map.Entry<String, Object> one : grant.set().entrySet()) {
      if (!Projection.covers(never, one.getKey())) {
        out = with(out, one.getKey(), one.getValue(), "", patch);
      }
    }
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
      Map<String, Object> row, Set<String> kept, String prefix, boolean patch) {
    Map<String, Object> out = new LinkedHashMap<>();
    row.forEach(
        (name, value) -> {
          String path = prefix + name;
          if (Projection.covers(kept, path)) {
            out.put(name, value);
          } else if (value instanceof Map<?, ?>
              && kept.stream().anyMatch(one -> Projection.inside(one, path))
              && (!patch || table.merges(path))) {
            Map<String, Object> inside =
                only(GrantedReads.object(value), kept, path + ".", patch);
            if (!inside.isEmpty()) {
              out.put(name, inside);
            }
          }
        });
    return out;
  }

  /** A row with a value of the server at {@code path}. */
  private Map<String, Object> with(
      Map<String, Object> row, String path, Object value, String prefix, boolean patch) {
    Map<String, Object> out = new LinkedHashMap<>(row);
    int dot = path.indexOf('.');
    if (dot < 0) {
      out.put(path, value);
      return out;
    }
    out.remove(path);
    String name = path.substring(0, dot);
    boolean object = row.get(name) instanceof Map;
    if (!object && patch && !table.merges(prefix + name)) {
      return out;
    }
    out.put(
        name,
        with(
            object ? GrantedReads.object(row.get(name)) : Map.of(),
            path.substring(dot + 1),
            value,
            prefix + name + ".",
            patch));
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
    return grant.check() == null
        ? null
        : written -> {
          if (written.matching(grant.check()) != written.rows().size()) {
            throw outside();
          }
        };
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
          String fields = String.join(", ", referred.fields());
          throw RequestException.forbidden(
              "Referenced row \"" + fields + "\" is outside your scope",
              "ARBAC_REFERENCE_OUT_OF_SCOPE",
              Map.of("fields", fields));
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
