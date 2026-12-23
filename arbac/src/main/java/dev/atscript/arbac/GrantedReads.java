package dev.atscript.arbac;

import dev.atscript.db.AtTable;
import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import dev.atscript.db.RequestException;
import dev.atscript.query.Aggregates;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** What a grant shows of a table, and of those its relations lead to. */
final class GrantedReads implements ReadRules {
  /** The rows of a relation there is not. */
  private static final ReadRules NOTHING =
      new ReadRules() {
        @Override
        public boolean visible(String path) {
          return false;
        }

        @Override
        public Map<String, Object> scope() {
          return Conditions.NOTHING;
        }

        @Override
        public Map<String, Object> scope(String relation) {
          return Conditions.NOTHING;
        }
      };

  private final AtTable table;
  private final Grant grant;
  private final Permissions<?> permissions;
  private final Set<String> identifiers;
  private final Projection projection;
  private final Map<String, GrantedReads> related = new HashMap<>();
  private final Map<String, Boolean> seen = new HashMap<>();

  private final Map<String, Object> scope;

  /** Whether the rows are to be written. */
  private final boolean changes;

  GrantedReads(AtTable table, Grant grant, Permissions<?> permissions) {
    this(table, grant, permissions, false);
  }

  GrantedReads(AtTable table, Grant grant, Permissions<?> permissions, boolean changes) {
    this(table, grant, permissions, changes, grant.filter());
  }

  private GrantedReads(
      AtTable table,
      Grant grant,
      Permissions<?> permissions,
      boolean changes,
      Map<String, Object> scope) {
    this.scope = scope;
    this.changes = changes;
    this.table = table;
    this.grant = grant;
    this.permissions = permissions;
    this.identifiers = Permissions.identifiers(table);
    this.projection = stored(grant.projection(), table);
  }

  /** The same of fewer rows. */
  GrantedReads within(Map<String, Object> filter) {
    return new GrantedReads(
        table, grant, permissions, changes, Conditions.both(scope, filter));
  }

  /**
   * A value that is stored as one is shown whole or not at all: something hidden in it hides it, and
   * to show only something of it does not show it.
   */
  private static Projection stored(Projection projection, AtTable table) {
    if (projection.paths.stream().allMatch(path -> table.storedIn(path) == null)) {
      return projection;
    }
    Set<String> out = new LinkedHashSet<>();
    for (String path : projection.paths) {
      String around = table.storedIn(path);
      if (around == null) {
        out.add(path);
      } else if (projection.mode == Projection.Mode.EXCEPT) {
        out.add(around);
      }
    }
    return projection.mode == Projection.Mode.EXCEPT
        ? Projection.except(out)
        : out.isEmpty() ? Projection.NONE : Projection.only(out);
  }

  @Override
  public boolean visible(String path) {
    return seen.computeIfAbsent(path, this::shown);
  }

  /** (what identifies a row can be asked for, whatever fields a role names) */
  @Override
  public boolean given(String path) {
    return !identifiers.contains(path) || projection.allows(path);
  }

  @Override
  public boolean namesFields() {
    return projection.mode == Projection.Mode.ONLY;
  }

  private boolean shown(String path) {
    if (identifiers.contains(path)) {
      return true;
    }
    AtTable.Relation relation = table.relation(path);
    if (relation == null) {
      return projection.allows(path);
    }
    String name = relation.name();
    Grant said = grant.related(name);
    if ((said == null || said.inherits()) && !projection.allows(name)) {
      return false;
    }
    GrantedReads inside = relation(relation);
    return inside != null
        && (path.length() == name.length() || inside.visible(path.substring(name.length() + 1)));
  }

  /** The rules for the rows of a relation, or null where there is no such relation. */
  GrantedReads relation(AtTable.Relation relation) {
    String name = relation.name();
    if (!related.containsKey(name)) {
      AtTable target = table.related(relation);
      Grant said = grant.related(name);
      Grant all = said;
      if (said == null || said.inherits()) {
        Grant own = permissions.readable(target);
        all = own == null || said == null ? own : said.and(own, target::fieldsIn);
      }
      related.put(name, all == null ? null : new GrantedReads(target, all, permissions));
    }
    return related.get(name);
  }

  @Override
  public Map<String, Object> scope() {
    if (changes && GrantedWrites.named(table, scope)) {
      throw GrantedWrites.outside();
    }
    return scope;
  }

  @Override
  public Map<String, Object> scope(String relation) {
    return related(relation).scope();
  }

  @Override
  public ReadRules related(String path) {
    if (changes) {
      // (rows inside those that are written: the grant says which relations take them, and that is all)
      return ReadRules.ALL;
    }
    AtTable.Relation relation = table.relation(path);
    GrantedReads inside =
        relation == null || !visible(relation.name()) ? null : relation(relation);
    if (inside == null) {
      return NOTHING;
    }
    String name = relation.name();
    return path.length() == name.length()
        ? inside
        : inside.related(path.substring(name.length() + 1));
  }

  // ── Controls ──────────────────────────────────────────────────────────────

  @Override
  public void uses(String relation) {
    Controls.Gate gate = grant.controls().gate("with");
    if (gate != null) {
      check("$with", gate, List.of(relation));
    }
  }

  private static void check(String control, Controls.Gate gate, List<String> named) {
    if (gate.closed()) {
      throw RequestException.forbidden(
          "Control \"" + control + "\" is not allowed for your role",
          "ARBAC_CONTROL_NOT_ALLOWED",
          Map.of("control", control));
    }
    for (String name : named) {
      if (!gate.names().contains(name)) {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("control", control);
        params.put("value", name);
        throw RequestException.forbidden(
            "Control \"" + control + "=" + name + "\" is not allowed for your role",
            "ARBAC_CONTROL_VALUE_NOT_ALLOWED",
            params);
      }
    }
  }

  @Override
  public String controls(QueryKind kind, Map<String, Object> controls) {
    gates(grant, controls);
    return null;
  }

  /** Refuses controls the grant does not allow. */
  static void gates(Grant grant, Map<String, Object> controls) {
    grant
        .controls()
        .gates()
        .forEach(
            (name, gate) -> {
              String control = "$" + name;
              if (name.equals("groupBy")) {
                // (a total of all rows groups too, by nothing)
                if (controls.get(control) != null || computes(controls)) {
                  check(control, gate, gate.closed() ? List.of() : grouped(controls));
                }
              } else if (controls.get(control) != null
                  && !(controls.get(control) instanceof List<?> list && list.isEmpty())) {
                check(control, gate, name.equals("with") ? loaded(controls, "") : List.of());
              }
            });
  }

  private static boolean computes(Map<String, Object> controls) {
    return controls.get("$select") instanceof List<?> select
        && select.stream().anyMatch(Map.class::isInstance);
  }

  /** The relations a {@code $with} names, with those inside: {@code author}, {@code author.books}. */
  private static List<String> loaded(Map<String, Object> controls, String prefix) {
    List<String> out = new ArrayList<>();
    if (controls.get("$with") instanceof List<?> entries) {
      for (Object entry : entries) {
        Map<String, Object> one = object(entry);
        String path = prefix + one.get("name");
        out.add(path);
        out.addAll(loaded(object(one.get("controls")), path + "."));
      }
    }
    return out;
  }

  /** The fields of the table a query groups by. */
  private static List<String> grouped(Map<String, Object> controls) {
    List<String> out = new ArrayList<>(Aggregates.groupByFields(controls));
    if (controls.get("$from") instanceof Map<?, ?> from) {
      // (those of the inner level are checked with it)
      if (from.get("$groupBy") instanceof List<?> keys) {
        out.removeAll(keys);
      }
      if (from.get("$select") instanceof List<?> select) {
        select.stream()
            .filter(Map.class::isInstance)
            .forEach(entry -> out.remove(Aggregates.resolveAlias(object(entry))));
      }
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }
}
