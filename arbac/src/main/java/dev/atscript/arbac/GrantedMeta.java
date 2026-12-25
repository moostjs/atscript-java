package dev.atscript.arbac;

import dev.atscript.AtNode;
import dev.atscript.db.AtTable;
import dev.atscript.db.WriteAction;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * What {@code /meta} tells someone of a table: the fields, relations, actions and controls that are
 * not refused to them. Fields they may only write are marked so, and those they may only read too.
 */
final class GrantedMeta {
  private static final List<String> RELATED = List.of("db.rel.to", "db.rel.from", "db.rel.via");
  private static final List<String> TOTALS =
      List.of(
          "aggregateFns", "aggregateExpressions", "bucketUnits", "conditionalAggregates",
          "distinctFieldLists", "nestedAggregates");
  private static final String HELP = "ui.valueHelp";
  private static final String FILL = "ui.valueHelp.fill";
  private static final String COLUMN = "ui.valueHelp.column";
  private static final String LABEL = "ui.valueHelp.label";

  /** The endpoints for each thing clients are told they can do. */
  private static final Map<String, List<String>> ACTIONS =
      Map.of(
          "one", List.of("getOne", "getOneComposite"),
          "remove", List.of("remove", "removeComposite"));

  private static final Map<String, WriteAction> WRITES =
      Map.of(
          "insert", WriteAction.INSERT,
          "update", WriteAction.UPDATE,
          "replace", WriteAction.REPLACE);

  /** How a query may be put, for one of the ways to ask: its controls, and the rules for them. */
  private record Asking(List<String> all, List<String> left, Controls rules) {}

  /** A table in the type: that of the metadata, or of rows related to it. */
  private record Level(AtTable table, GrantedReads reads, boolean own, boolean gates) {}

  private final GovernedTable governed;
  private final AtNode from;
  private final AtTable table;
  private final Permissions<?> permissions;
  private final Map<String, Grant> grants = new LinkedHashMap<>();

  /** What is written, by any of the actions that do; {@link #writable} is null for all fields. */
  private boolean writes;

  private Set<String> writable = new HashSet<>();
  private final Set<String> nested = new HashSet<>();
  private final Set<String> forced = new HashSet<>();
  private final Set<String> locked = new HashSet<>();
  private final Set<String> computed = new HashSet<>();
  private String version;

  GrantedMeta(GovernedTable governed, Permissions<?> permissions) {
    this.governed = governed;
    this.from = governed.type();
    this.table = governed.table();
    this.permissions = permissions;
  }

  GrantedMeta(AtNode form, Permissions<?> permissions) {
    this.governed = null;
    this.from = form;
    this.table = null;
    this.permissions = permissions;
  }

  /** (a form is of no table: it only may refer to some) */
  Map<String, Object> form(Map<String, Object> told) {
    return gated(told, new Level(null, null, false, true));
  }

  /** {@code all}: what one is told who may do everything. */
  Map<String, Object> of(Map<String, Object> all) {
    Map<String, Object> crud = new LinkedHashMap<>();
    object(all.get("crud"))
        .forEach(
            (what, controls) -> {
              List<Grant> any =
                  ACTIONS.getOrDefault(what, List.of(what)).stream()
                      .map(action -> permissions.grant(governed, action))
                      .filter(grant -> grant != null)
                      .toList();
              if (!any.isEmpty()) {
                grants.put(what, Grant.either(any));
                crud.put(what, controls);
              }
            });
    Map<String, Object> out = new LinkedHashMap<>(all);
    out.put("crud", crud);
    if (table == null) {
      // (a list told only of fields that are shown)
      out.put("type", gated(object(all.get("type")), new Level(null, null, false, true)));
      controls(out);
      return out;
    }
    version = (String) all.get("versionColumn");
    writes();
    List<Grant> reading =
        grants.entrySet().stream()
            .filter(one -> !GovernedTable.WRITES.contains(one.getKey()))
            .map(Map.Entry::getValue)
            .toList();
    Grant told = permissions.grant(governed, "meta");
    if (!reading.isEmpty()) {
      prune(out, new GrantedReads(table, Grant.either(reading), permissions));
      controls(out);
    } else if (writes) {
      // (who only writes needs the fields for that)
      prune(out, null);
    } else if (told != null) {
      prune(out, new GrantedReads(table, told, permissions));
    }
    if (told != null) {
      withoutHidden(out, new GrantedReads(table, told, permissions));
    }
    return out;
  }

  /** Takes out the fields the application computes that are hidden from who asks for this. */
  private void withoutHidden(Map<String, Object> out, GrantedReads reads) {
    List<String> hidden =
        object(out.get("fields")).entrySet().stream()
            .filter(field -> Boolean.TRUE.equals(object(field.getValue()).get("hostComputed")))
            .map(Map.Entry::getKey)
            .filter(path -> !table.visible(path, reads))
            .toList();
    if (hidden.isEmpty()) {
      return;
    }
    Map<String, Object> fields = new LinkedHashMap<>(object(out.get("fields")));
    Map<String, Object> node = object(out.get("type"));
    Map<String, Object> type = object(node.get("type"));
    Map<String, Object> props = new LinkedHashMap<>(object(type.get("props")));
    fields.keySet().removeAll(hidden);
    props.keySet().removeAll(hidden);
    out.put("fields", fields);
    out.put("type", with(node, "type", with(type, "props", props)));
  }

  // ── What is written ───────────────────────────────────────────────────────

  private record Write(Set<String> fields, Set<String> set, Set<String> never) {
    /** Whether nothing of the field is written. */
    boolean skips(String path) {
      return Projection.covers(never, path)
          || fields != null
              && !Projection.covers(fields, path)
              && fields.stream().noneMatch(field -> Projection.inside(field, path));
    }
  }

  private void writes() {
    List<Write> all = new ArrayList<>();
    AtTable written = table.entry() == null ? table : table.entry();
    WRITES.forEach(
        (what, action) -> {
          Grant grant = grants.get(what);
          if (grant != null) {
            Set<String> never = written.neverSet(action);
            all.add(new Write(without(grant.writes(), never), without(grant.set().keySet(), never), never));
            nested.addAll(grant.nestedWrites());
          }
        });
    writes = !all.isEmpty();
    for (Write one : all) {
      if (one.fields == null) {
        writable = null;
      } else if (writable != null) {
        writable.addAll(one.fields);
      }
      for (String path : one.set) {
        if (all.stream().allMatch(other -> Projection.covers(other.set, path) || other.skips(path))) {
          forced.add(path);
        }
      }
      for (String path : one.never) {
        if (all.stream().allMatch(other -> other.skips(path))) {
          locked.add(path);
        }
      }
    }
    computed.addAll(table.computed());
    computed.addAll(table.own());
  }

  private static Set<String> without(Set<String> paths, Set<String> never) {
    if (paths == null) {
      return null;
    }
    Set<String> out = new HashSet<>(paths);
    out.removeIf(path -> Projection.covers(never, path));
    return out;
  }

  private boolean written(String path) {
    int dot = path.indexOf('.');
    AtTable.Relation relation = table.relation(path);
    return writes
        && !Projection.covers(computed, path)
        && !Projection.covers(locked, path)
        && !Projection.covers(forced, path)
        && (relation == null || nested.contains(dot < 0 ? path : path.substring(0, dot)))
        && (writable == null || Projection.covers(writable, path));
  }

  private boolean writtenInside(String path) {
    return writes
        && writable != null
        && writable.stream().anyMatch(field -> Projection.inside(field, path));
  }

  /** Whether a field that is shown cannot be written: not those a form sends to name the row. */
  private boolean kept(String path) {
    if (!writes
        || path.equals(version)
        || Projection.covers(Permissions.identifiers(table), path)) {
      return false;
    }
    return Projection.covers(forced, path) || !written(path) && !writtenInside(path);
  }

  // ── Fields ────────────────────────────────────────────────────────────────

  private static boolean visible(String path, Level level) {
    return level.reads == null || level.table.visible(path, level.reads);
  }

  private void prune(Map<String, Object> out, GrantedReads reads) {
    Level level = new Level(table, reads, true, reads != null);
    Map<String, Object> fields = new LinkedHashMap<>();
    object(out.get("fields"))
        .forEach(
            (path, raw) -> {
              Map<String, Object> field = object(raw);
              if (visible(path, level)) {
                fields.put(
                    path,
                    !Boolean.TRUE.equals(field.get("readOnly")) && kept(path)
                        ? with(field, "readOnly", true)
                        : field);
              } else if (written(path)) {
                Map<String, Object> only = with(field, "writeOnly", true);
                only.put("filterable", false);
                only.put("sortable", false);
                only.keySet().removeAll(List.of("groupable", "numeric", "bucketable", "geo"));
                fields.put(path, only);
              }
            });
    out.put("fields", fields);
    out.put(
        "relations",
        objects(out.get("relations")).stream()
            .filter(relation -> visible((String) relation.get("name"), level))
            .toList());
    Object type = out.get("type");
    out.put(
        "type",
        prune(
            permissions.known(
                "type " + table.type().id() + " " + object(object(type).get("metadata")).get("db.http.path"),
                () -> new Inlining(object(type)).all()),
            level, "", false));
    if (version != null && !visible(version, level)) {
      out.remove("versionColumn");
    }
  }

  /** {@code branch}: inside a union, whose parts may have fields of the same name. */
  private Map<String, Object> prune(
      Map<String, Object> node, Level level, String base, boolean branch) {
    Map<String, Object> type = object(node.get("type"));
    if (type.get("of") != null) {
      return with(
          node, "type", with(type, "of", prune(object(type.get("of")), level, base, branch)));
    }
    if (type.get("items") != null) {
      return with(
          node,
          "type",
          with(
              type,
              "items",
              objects(type.get("items")).stream()
                  .map(item -> prune(item, level, base, true))
                  .toList()));
    }
    if (type.get("props") == null) {
      return node;
    }
    Map<String, Object> props = new LinkedHashMap<>();
    object(type.get("props"))
        .forEach(
            (name, raw) -> {
              Map<String, Object> prop = object(raw);
              Map<String, Object> left =
                  base.isEmpty() && related(name, prop, level)
                      ? relation(name, prop, level)
                      : field(base.isEmpty() ? name : base + "." + name, prop, level, base, branch);
              if (left != null) {
                props.put(name, left);
              }
            });
    Map<String, Object> out = with(node, "type", with(type, "props", props));
    return base.isEmpty() ? inner(out, level, false) : out;
  }

  private static boolean related(String name, Map<String, Object> prop, Level level) {
    AtTable.Relation relation = level.table.relation(name);
    return relation != null || RELATED.stream().anyMatch(object(prop.get("metadata"))::containsKey);
  }

  private Map<String, Object> relation(String name, Map<String, Object> prop, Level level) {
    if (!visible(name, level)) {
      return level.own && written(name)
          ? marked(listed(prop, name), "db.writeOnly")
          : null;
    }
    AtTable.Relation relation = level.table.relation(name);
    if (level.reads == null || relation == null) {
      return level.reads == null ? prop : null;
    }
    Level inside =
        new Level(
            level.table.related(relation), level.reads.relation(relation), false, true);
    return prune(prop, inside, "", false);
  }

  /** Rows that can be written, without the relations of theirs that cannot. */
  private Map<String, Object> listed(Map<String, Object> node, String at) {
    Map<String, Object> type = object(node.get("type"));
    if (type.get("of") != null) {
      return with(node, "type", with(type, "of", listed(object(type.get("of")), at)));
    }
    if (type.get("items") != null) {
      return with(
          node,
          "type",
          with(
              type,
              "items",
              objects(type.get("items")).stream().map(item -> listed(item, at)).toList()));
    }
    if (type.get("props") == null) {
      return node;
    }
    Map<String, Object> props = new LinkedHashMap<>();
    object(type.get("props"))
        .forEach(
            (name, raw) -> {
              Map<String, Object> prop = object(raw);
              String path = at + "." + name;
              if (RELATED.stream().noneMatch(object(prop.get("metadata"))::containsKey)) {
                props.put(name, prop);
              } else if (nested.contains(path)) {
                props.put(name, listed(prop, path));
              }
            });
    return with(node, "type", with(type, "props", props));
  }

  private Map<String, Object> field(
      String path, Map<String, Object> prop, Level level, String base, boolean branch) {
    Map<String, Object> own = filled(prop, base, level);
    if (visible(path, level)) {
      Map<String, Object> left = prune(own, level, path, branch);
      return pointing(
          level.own && Projection.covers(forced, path) ? marked(left, "meta.readonly") : left,
          level);
    }
    if (level.own && written(path)) {
      return pointing(marked(own, "db.writeOnly"), level);
    }
    return level.own && writtenInside(path)
        ? pointing(marked(prune(own, level, path, branch), "db.writeOnly"), level)
        : null;
  }

  private static Map<String, Object> marked(Map<String, Object> node, String mark) {
    return with(node, "metadata", with(object(node.get("metadata")), mark, true));
  }

  // ── What fields refer to ──────────────────────────────────────────────────

  /** Without the fields a choice would fill in that are not there, or not to be set. */
  private Map<String, Object> filled(Map<String, Object> node, String base, Level level) {
    Map<String, Object> metadata = object(node.get("metadata"));
    if (!(metadata.get(FILL) instanceof List<?> fills)) {
      return node;
    }
    List<Map<String, Object>> left =
        objects(fills).stream()
            .filter(
                fill -> {
                  if (!(fill.get("local") instanceof String local)) {
                    return false;
                  }
                  String path = base.isEmpty() ? local : base + "." + local;
                  return !(level.own && Projection.covers(forced, path))
                      && (visible(path, level) || level.own && written(path));
                })
            .toList();
    return left.size() == fills.size()
        ? node
        : with(
            node,
            "metadata",
            left.isEmpty() ? without(metadata, FILL) : with(metadata, FILL, left));
  }

  /** A field and what is in it without references to rows or fields that are not shown. */
  private Map<String, Object> pointing(Map<String, Object> node, Level level) {
    return level.gates ? inner(references(node, level), level, false) : node;
  }

  /** The same for what is in the node; {@code deep}: its fields too. */
  private Map<String, Object> inner(Map<String, Object> node, Level level, boolean deep) {
    if (!level.gates) {
      return node;
    }
    Map<String, Object> type = object(node.get("type"));
    if (type.get("of") != null) {
      return with(node, "type", with(type, "of", gated(object(type.get("of")), level)));
    }
    if (type.get("items") != null) {
      return with(
          node,
          "type",
          with(
              type,
              "items",
              objects(type.get("items")).stream().map(item -> gated(item, level)).toList()));
    }
    Map<String, Object> out = new LinkedHashMap<>(type);
    if (deep && type.get("props") != null) {
      Map<String, Object> props = new LinkedHashMap<>(object(type.get("props")));
      props.replaceAll(
          (name, prop) ->
              RELATED.stream().anyMatch(object(object(prop).get("metadata"))::containsKey)
                  ? prop
                  : gated(object(prop), level));
      out.put("props", props);
    }
    if (type.get("propsPatterns") instanceof List<?> patterns && !patterns.isEmpty()) {
      out.put(
          "propsPatterns",
          objects(patterns).stream()
              .map(one -> with(one, "def", gated(object(one.get("def")), level)))
              .toList());
    }
    return with(node, "type", out);
  }

  private Map<String, Object> gated(Map<String, Object> node, Level level) {
    return inner(references(node, level), level, true);
  }

  /** What a field refers to: rows of a type, by some of their fields. */
  private record Target(String type, List<String> fields) {}

  private Map<String, Object> references(Map<String, Object> node, Level level) {
    Map<String, Object> out = node;
    Map<String, Object> metadata = object(node.get("metadata"));
    Target own = null;
    if (node.get("ref") != null) {
      own = reference(object(node.get("ref")), metadata);
      if (!shown(own, level)) {
        out = without(out, "ref");
        if (metadata.get(HELP) == null) {
          metadata = withoutHelp(metadata);
        }
      }
    }
    if (metadata.get(HELP) != null) {
      own = help(object(metadata.get(HELP)), picked(metadata));
      if (!shown(own, level)) {
        metadata = without(withoutHelp(metadata), HELP);
      }
    }
    if (metadata.get(LABEL) != null) {
      Object field = metadata.get(LABEL) instanceof Map<?, ?> label ? label.get("field") : null;
      if (own == null
          || !(field instanceof String name)
          || !shown(new Target(own.type, List.of(name)), level)) {
        metadata = without(metadata, LABEL);
      }
    }
    if (metadata != node.get("metadata")) {
      out = with(out, "metadata", metadata);
    }
    if (out.get("ref") != null) {
      Map<String, Object> ref = object(out.get("ref"));
      Map<String, Object> type = object(ref.get("type"));
      Map<String, Object> told = object(type.get("metadata"));
      if (told != null
          && told.get(HELP) != null
          && !shown(help(object(told.get(HELP)), picked(told)), level)) {
        out = with(out, "ref", with(ref, "type", with(type, "metadata", without(told, HELP))));
      }
    }
    return out;
  }

  private static Target reference(Map<String, Object> ref, Map<String, Object> metadata) {
    List<String> fields = new ArrayList<>();
    if (ref.get("field") instanceof String field && !field.isEmpty()) {
      fields.add(field);
    }
    if (metadata.get(HELP) == null) {
      fields.addAll(picked(metadata));
    }
    return new Target((String) object(ref.get("type")).get("id"), fields);
  }

  /** The fields of the other rows that are shown when one of them is chosen, or taken from it. */
  private static List<String> picked(Map<String, Object> metadata) {
    List<String> out = new ArrayList<>();
    if (metadata.get(FILL) instanceof List<?> fills) {
      for (Map<String, Object> fill : objects(fills)) {
        if (fill.get("targetField") instanceof String field) {
          out.add(field);
        }
      }
    }
    if (metadata.get(COLUMN) instanceof List<?> columns) {
      columns.stream().filter(String.class::isInstance).forEach(one -> out.add((String) one));
    }
    return out;
  }

  private static Target help(Map<String, Object> help, List<String> picked) {
    Object target = help.get("target");
    if (target instanceof Map<?, ?> map && map.get("type") instanceof Map<?, ?> type) {
      target = type;
    }
    List<String> fields = new ArrayList<>(picked);
    if (help.get("field") instanceof String field) {
      fields.add(field);
    }
    compared(help.get("filter"), fields);
    return new Target(
        target instanceof Map<?, ?> map && map.get("id") instanceof String id ? id : null, fields);
  }

  /** The fields of the other rows a condition is about. */
  private static void compared(Object condition, List<String> out) {
    if (condition instanceof List<?> list) {
      list.forEach(one -> compared(one, out));
    } else if (condition instanceof Map<?, ?> map) {
      if (map.get("left") instanceof Map<?, ?> left) {
        out.add(String.valueOf(left.get("field")));
      } else {
        map.values().forEach(one -> compared(one, out));
      }
    }
  }

  private boolean shown(Target target, Level level) {
    if (target.type == null) {
      return false;
    }
    if (level.table != null && target.type.equals(level.table.type().id())) {
      return target.fields.stream().allMatch(field -> visible(field, level));
    }
    if (target.fields.isEmpty() && !permissions.rows(target.type, from)) {
      return true;
    }
    Predicate<String> seen = permissions.seen(target.type);
    return seen != null && target.fields.stream().allMatch(seen);
  }

  private static Map<String, Object> withoutHelp(Map<String, Object> metadata) {
    return without(without(without(metadata, FILL), COLUMN), LABEL);
  }

  // ── Controls ──────────────────────────────────────────────────────────────

  private static boolean off(String control, List<String> all, Controls rules) {
    Controls.Gate gate = rules.gate(control);
    if (gate != null && gate.closed() && !control.equals("filter") && !control.equals("insights")) {
      return true;
    }
    return switch (control) {
      case "index", "fuzzy", "rank", "snippet" ->
          all.contains("search") && off("search", all, rules);
      case "vector" -> off("search", all, rules);
      case "threshold" -> off("vector", all, rules);
      case "rowOrder", "from" -> off("groupBy", all, rules) || off("select", all, rules);
      case "nulls" ->
          off("sort", all, rules) && (!all.contains("rowOrder") || off("rowOrder", all, rules));
      default -> false;
    };
  }

  private void controls(Map<String, Object> out) {
    if (grants.values().stream().allMatch(grant -> grant.controls().gates().isEmpty())) {
      return;
    }
    List<Asking> ways = new ArrayList<>();
    Map<String, Object> crud = new LinkedHashMap<>();
    object(out.get("crud"))
        .forEach(
            (what, raw) -> {
              List<String> all = ((List<?>) raw).stream().map(String.class::cast).toList();
              Controls rules =
                  GovernedTable.WRITES.contains(what)
                      ? Controls.ALL
                      : grants.get(what).controls();
              List<String> left = all.stream().filter(one -> !off(one, all, rules)).toList();
              crud.put(what, left);
              ways.add(new Asking(all, left, rules));
            });
    out.put("crud", crud);
    boolean totals = open(ways, null, null, "groupBy", "select");
    boolean sorts = open(ways, null, null, "sort");
    Map<String, Object> fields = new LinkedHashMap<>();
    object(out.get("fields"))
        .forEach(
            (path, raw) -> {
              Map<String, Object> field = new LinkedHashMap<>(object(raw));
              if (!open(ways, "groupBy", path, "groupBy")) {
                field.remove("groupable");
              }
              if (!open(ways, "groupBy", path, "groupBy", "select")) {
                field.remove("bucketable");
              }
              if (!totals) {
                field.remove("numeric");
              }
              if (!sorts) {
                field.put("sortable", false);
              }
              fields.put(path, field);
            });
    out.put("fields", fields);
    out.put(
        "relations",
        objects(out.get("relations")).stream()
            .filter(one -> open(ways, "with", (String) one.get("name"), "with"))
            .map(
                one ->
                    open(ways, "with", (String) one.get("name"), "filter", "with")
                        ? one
                        : without(one, "filterable"))
            .toList());
    if (!totals) {
      out.keySet().removeAll(TOTALS);
    }
    if (!open(ways, null, null, "from")) {
      out.remove("nestedAggregates");
    }
    if (!open(ways, null, null, "nulls")) {
      out.remove("nullsPlacement");
    }
    boolean search = open(ways, null, null, "search");
    boolean vector = search && open(ways, null, null, "search", "vector");
    boolean named = open(ways, null, null, "search", "index");
    out.put(
        "searchIndexes",
        objects(out.get("searchIndexes")).stream()
            .filter(
                index ->
                    "vector".equals(index.get("type"))
                        ? vector
                        : search && (named || Boolean.TRUE.equals(index.get("isDefault"))))
            .toList());
    if (!search) {
      out.put("searchable", false);
    }
    if (!vector) {
      out.put("vectorSearchable", false);
    }
  }

  /**
   * Whether some way to ask that has these controls keeps them all, and lets {@code gate} name {@code
   * name}. So too where there is no such way.
   */
  private static boolean open(
      List<Asking> ways, String gate, String name, String... controls) {
    List<String> needed = List.of(controls);
    List<Asking> having = ways.stream().filter(way -> way.all.containsAll(needed)).toList();
    return having.isEmpty()
        || having.stream()
            .anyMatch(
                way -> {
                  Controls.Gate rule = gate == null ? null : way.rules.gate(gate);
                  return way.left.containsAll(needed)
                      && (rule == null || rule.closed() || rule.names().contains(name));
                });
  }

  // ── The type, written out ─────────────────────────────────────────────────

  /**
   * Writes a type out wherever it is used: what is hidden differs from place to place. One inside
   * itself stays a reference to the one around it.
   */
  static final class Inlining {
    /** (types that use each other many times over grow without end: the rest is left out) */
    private static final int MOST = 20_000;

    private final Map<String, Object> root;
    private final Map<String, Map<String, Object>> bodies = new HashMap<>();
    private int left = MOST;
    private int count;

    Inlining(Map<String, Object> root) {
      this.root = root;
    }

    Map<String, Object> all() {
      collect(root);
      return bodies.isEmpty() ? root : write(root, Map.of(), false);
    }

    private static boolean reference(Map<String, Object> type) {
      return "$ref".equals(type.get("kind"));
    }

    private void collect(Map<String, Object> node) {
      Map<String, Object> type = object(node.get("type"));
      if (reference(type)) {
        return;
      }
      if (node.get("id") instanceof String id) {
        bodies.putIfAbsent(id, node);
      }
      if (type.get("props") != null) {
        object(type.get("props")).values().forEach(prop -> collect(object(prop)));
        objects(type.getOrDefault("propsPatterns", List.of()))
            .forEach(one -> collect(object(one.get("def"))));
      } else if (type.get("of") != null) {
        collect(object(type.get("of")));
      } else if (type.get("items") != null) {
        objects(type.get("items")).forEach(this::collect);
      }
    }

    private Map<String, Object> write(
        Map<String, Object> node, Map<String, String> around, boolean copying) {
      Map<String, Object> type = object(node.get("type"));
      if (reference(type)) {
        String id = (String) type.get("id");
        if (around.containsKey(id)) {
          return with(node, "type", with(type, "id", around.get(id)));
        }
        Map<String, Object> body = bodies.get(id);
        if (body == null) {
          return node;
        }
        Map<String, Object> copy = write(body, around, true);
        if (copy == null || !Boolean.TRUE.equals(type.get("own"))) {
          return copy;
        }
        Map<String, Object> out = without(without(copy, "ref"), "optional");
        out.put("metadata", node.get("metadata"));
        for (String key : List.of("optional", "ref")) {
          if (node.get(key) != null) {
            out.put(key, node.get(key));
          }
        }
        return out;
      }
      if (copying && --left < 0) {
        return null;
      }
      Map<String, Object> out = node;
      Map<String, String> inside = around;
      if (node.get("id") instanceof String id) {
        String own = id + "#" + ++count;
        inside = new HashMap<>(around);
        inside.put(id, own);
        out = with(node, "id", own);
      }
      Map<String, String> outer = inside;
      if (type.get("props") != null) {
        Map<String, Object> props = new LinkedHashMap<>();
        object(type.get("props"))
            .forEach(
                (name, prop) -> {
                  Map<String, Object> copy = write(object(prop), outer, copying);
                  if (copy != null) {
                    props.put(name, copy);
                  }
                });
        List<Object> patterns = new ArrayList<>();
        for (Map<String, Object> one : objects(type.getOrDefault("propsPatterns", List.of()))) {
          Map<String, Object> copy = write(object(one.get("def")), outer, copying);
          if (copy != null) {
            patterns.add(with(one, "def", copy));
          }
        }
        return with(
            out, "type", with(with(type, "props", props), "propsPatterns", patterns));
      }
      if (type.get("of") != null) {
        return with(
            out, "type", with(type, "of", orNothing(write(object(type.get("of")), outer, copying))));
      }
      if (type.get("items") != null) {
        return with(
            out,
            "type",
            with(
                type,
                "items",
                objects(type.get("items")).stream()
                    .map(item -> orNothing(write(item, outer, copying)))
                    .toList()));
      }
      return out;
    }

    private static Map<String, Object> orNothing(Map<String, Object> node) {
      return node != null
          ? node
          : Map.of(
              "$v", 2,
              "type",
                  Map.of(
                      "kind", "object", "props", Map.of(), "propsPatterns", List.of(),
                      "tags", List.of()),
              "metadata", Map.of());
    }
  }

  // ── Plain values ──────────────────────────────────────────────────────────

  private static Map<String, Object> with(Map<String, Object> map, String key, Object value) {
    Map<String, Object> out = new LinkedHashMap<>(map);
    out.put(key, value);
    return out;
  }

  private static Map<String, Object> without(Map<String, Object> map, String key) {
    Map<String, Object> out = new LinkedHashMap<>(map);
    out.remove(key);
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> objects(Object value) {
    return (List<Map<String, Object>>) value;
  }
}
