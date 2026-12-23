package dev.atscript.db;

import dev.atscript.db.ActionSource.Access;
import dev.atscript.db.ActionSource.Batch;
import dev.atscript.db.ActionSource.Runner;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The actions of one table as a view offers them. The table decides who may run them, and on what. */
final class OfferedActions {
  private final TableActions view;
  private final TableActions of;
  private final ActionSource source;
  private final List<TableAction> actions;

  /** The fields of the key of the table, each with the path of the view. */
  private final Map<String, String> ids;

  private final List<String> paths;

  /** {@code taken} are the names the view has already. */
  OfferedActions(TableActions view, ActionSource source, Set<String> taken) {
    this.view = view;
    this.of = source.table();
    this.source = source;
    for (String name : source.actions()) {
      TableAction action = of.get(name);
      require(action != null, "there is no action \"" + name + "\"");
      require(action.level != TableAction.Level.TABLE, "\"" + name + "\" is not for rows");
    }
    this.actions =
        of.ofRows().stream()
            .filter(one -> source.actions().isEmpty() || source.actions().contains(one.name))
            .toList();
    for (TableAction action : actions) {
      require(taken.add(action.name), "there is another action \"" + action.name + "\"");
    }
    this.ids = source.ids().isEmpty() ? derived() : checked(source.ids());
    this.paths = List.copyOf(new LinkedHashSet<>(ids.values()));
  }

  private void require(boolean met, String problem) {
    if (!met) {
      throw new IllegalArgumentException(
          "\"" + view.table.name() + "\" cannot offer the actions of \"" + of.table.name() + "\": "
              + problem);
    }
  }

  private Map<String, String> checked(Map<String, String> given) {
    require(
        of.table.rowIds().stream().anyMatch(id -> given.keySet().equals(Set.copyOf(id.fields()))),
        given.keySet() + " is no key of it");
    given.forEach(
        (field, path) -> {
          AtColumn column = view.table.columns().get(path);
          require(
              column != null && !column.writeOnly() && !column.sealed(),
              "there is no field \"" + path + "\" to read \"" + field + "\" from");
        });
    return given;
  }

  /** Where the view shows the fields the rows of the table are addressed by. */
  private Map<String, String> derived() {
    List<String> fields = of.table.preferredId();
    require(!fields.isEmpty(), "its rows have no key");
    Map<String, String> out = new LinkedHashMap<>();
    for (String field : fields) {
      List<String> from = List.of(of.table.name(), of.table.columns().get(field).name());
      List<String> shown =
          view.table.columns().values().stream()
              .filter(column -> from.equals(column.from()))
              .map(AtColumn::path)
              .toList();
      require(
          shown.size() == 1,
          (shown.isEmpty() ? "no field shows" : shown + " all show")
              + " its \"" + field + "\", so say which field to take");
      out.put(field, shown.get(0));
    }
    return out;
  }

  /** The action of that name, or null. */
  TableAction get(String name) {
    return actions.stream().filter(one -> one.name.equals(name)).findFirst().orElse(null);
  }

  List<String> paths() {
    return paths;
  }

  /** Whether these rules show the fields that tell the rows of the table. */
  boolean visible(ReadRules rules) {
    return paths.stream().allMatch(path -> view.table.visible(path, rules));
  }

  // ── What clients are told ─────────────────────────────────────────────────

  /** The entries of {@code /meta}, for a view served at {@code httpPath}. */
  List<Map<String, Object>> meta(String httpPath) {
    Access access = source.access().get();
    if (access == null) {
      return List.of();
    }
    List<String> own = view.table.preferredId();
    boolean same =
        paths.size() == own.size()
            && paths.containsAll(own)
            && ids.entrySet().stream().allMatch(one -> one.getKey().equals(one.getValue()));
    List<Map<String, Object>> out = new ArrayList<>();
    for (TableAction action : actions) {
      if (!access.actions().allows(action.name)) {
        continue;
      }
      Map<String, Object> entry = action.meta(source.path());
      entry.remove("queryTarget");
      entry.put("owner", source.path());
      if (!same) {
        entry.put("idMap", ids);
      }
      if (action.form != null && action.form.url() == null) {
        entry.put("formUrl", source.path() + "/meta/form/" + encoded(action.form.name()));
      }
      if (takesQuery(action)) {
        entry.put(
            "queryTarget",
            Map.of(
                "maxRows", action.queryTarget.maxRows(),
                "url", httpPath + "/delegated-actions/" + encoded(action.name)));
      }
      out.add(entry);
    }
    return out;
  }

  private static String encoded(String name) {
    return URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
  }

  /** (where the path has a variable, only the client knows its value) */
  private static boolean takesQuery(TableAction action) {
    return action.queryTarget != null && action.path != null && !action.path.contains("{");
  }

  /** What tells the actions of rows of the table; null when this request can have none. */
  private RowActions listed(Access access) {
    return access == null ? null : of.listed(actions, access.reads(), access.actions());
  }

  /** Adds to what the rows of the view can have what the rows of the table they show can. */
  void addTo(List<Map<String, Object>> rows, List<RowActions.Listed> found) {
    Access access = rows.isEmpty() ? null : source.access().get();
    RowActions listed = listed(access);
    if (listed == null) {
      return;
    }
    List<Map<String, Object>> asked = new ArrayList<>();
    List<Integer> at = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      Map<String, Object> id = id(rows.get(i));
      if (id != null) {
        asked.add(id);
        at.add(i);
      }
    }
    if (asked.isEmpty()) {
      return;
    }
    Condition within = of.source.within(access.reads().scope());
    List<Map<String, Object>> shown = of.ids.find(asked, within, listed.columns(), null);
    List<Map<String, Object>> there = new ArrayList<>();
    List<RowActions.Listed> into = new ArrayList<>();
    for (int i = 0; i < shown.size(); i++) {
      if (shown.get(i) != null) {
        there.add(shown.get(i));
        into.add(found.get(at.get(i)));
      }
    }
    List<RowActions.Listed> told = listed.of(there);
    for (int i = 0; i < told.size(); i++) {
      into.get(i).add(told.get(i));
    }
  }

  /** The id of the row of the table that a row of the view shows, or null for none. */
  private Map<String, Object> id(Map<String, Object> row) {
    Map<String, Object> out = new LinkedHashMap<>();
    ids.forEach((field, path) -> out.put(field, Values.at(row, path)));
    return out.containsValue(null) ? null : out;
  }

  /** What the row can have that some fields of the view name, given as texts; null if they name none. */
  RowActions.Listed available(Map<String, String> texts) {
    if (!texts.keySet().containsAll(paths)) {
      return null;
    }
    Access access = source.access().get();
    RowActions listed = listed(access);
    Map<String, String> key = new LinkedHashMap<>();
    ids.forEach((field, path) -> key.put(field, texts.get(path)));
    List<String> fields = List.copyOf(key.keySet());
    if (listed == null) {
      return RowActions.Listed.none();
    }
    Object now = of.keys.now(key, RowIdUse.Purpose.AVAILABLE, access.reads());
    return of.available(
        now == key ? of.keys.key(fields, key) : of.keys.filters(now, access.reads()),
        fields,
        access.reads(),
        listed);
  }

  // ── A run on the rows a query of the view names ───────────────────────────

  /** As {@link TableActions#runOffered}. */
  Map<String, Object> run(TableAction action, Object body, ReadRules reads, Runner runner) {
    if (!takesQuery(action)) {
      throw QueryRows.invalid(
          action.name, "Action \"" + action.name + "\" does not accept a query target");
    }
    if (body != null && !(body instanceof Map)) {
      throw QueryRows.invalid(action.name, "Action body must be an object of shape { query, input? }");
    }
    Map<String, Object> given = body == null ? Map.of() : Values.object(body);
    if (given.containsKey("ids")) {
      throw QueryRows.invalid(
          action.name, "This route takes a `query` — post `ids` to the action's own route");
    }
    if (!given.containsKey("query")) {
      throw QueryRows.invalid(action.name, "`query` is required");
    }
    Access access = source.access().get();
    if (access == null || !access.actions().allows(action.name)) {
      throw RequestException.forbiddenAction(action.name);
    }
    List<String> identity = view.table.preferredId().isEmpty() ? paths : view.table.preferredId();
    Set<String> read = new LinkedHashSet<>(identity);
    read.addAll(paths);
    QueryRows query =
        QueryRows.of(
            new QueryRows.Ask(
                view,
                action.name,
                action.queryTarget.maxRows(),
                action.maxIds,
                reads,
                view.source.within(reads.scope()),
                List.copyOf(read),
                paths,
                List.of()),
            given.get("query"));
    int matched = query.ids().size();
    if (query.dryRun()) {
      return Map.of("matched", matched);
    }
    Set<String> excluded = excluded(query.excluded());
    Map<String, Map<String, Object>> wanted = new LinkedHashMap<>();
    Outcome out = new Outcome();
    for (Map<String, Object> row : query.ids()) {
      Map<String, Object> id = id(row);
      if (id == null) {
        List<String> told =
            identity.stream().filter(path -> view.table.visible(path, reads)).toList();
        out.skipped.add(entry(RowIds.key(row, told), "unmapped"));
      } else if (!excluded.contains(RowIds.text(id))) {
        wanted.putIfAbsent(RowIds.text(id), id);
      }
    }
    List<Map<String, Object>> all = List.copyOf(wanted.values());
    int size = Math.min(action.queryTarget.batchSize(), action.maxIds);
    for (int from = 0; from < all.size(); from += size) {
      int next = Math.min(from + size, all.size());
      List<Map<String, Object>> batch = current(all.subList(from, next), query, out);
      if (batch.isEmpty()) {
        continue;
      }
      Map<String, Object> request = new LinkedHashMap<>();
      request.put("ids", batch);
      if (given.containsKey("input")) {
        request.put("input", given.get("input"));
      }
      Batch done = runner.run(source.path() + action.path, request);
      if (done.failure() != null && !out.ran && !done.ran()) {
        return null;
      }
      out.add(done, batch);
      if (out.aborted != null) {
        all.subList(next, all.size()).forEach(id -> out.failed.add(entry(id, "not run")));
        break;
      }
    }
    return out.summary(matched);
  }

  /** The rows of the table that are left out, whatever other rows of the view show them too. */
  private Set<String> excluded(List<Map<String, Object>> given) {
    List<Map<String, Object>> rows = new ArrayList<>();
    List<Map<String, Object>> named = new ArrayList<>();
    for (Map<String, Object> id : given) {
      (id.keySet().equals(Set.copyOf(paths)) ? rows : named).add(id);
    }
    if (!named.isEmpty()) {
      rows.addAll(view.ids.find(named, Condition.ALL, view.table.columns(paths), null));
    }
    Set<String> out = new HashSet<>();
    for (Map<String, Object> row : rows) {
      Map<String, Object> id = row == null ? null : id(row);
      if (id != null) {
        out.add(RowIds.text(id));
      }
    }
    return out;
  }

  /** Those of some rows that the view still shows among the ones the query names. */
  private List<Map<String, Object>> current(
      List<Map<String, Object>> batch, QueryRows query, Outcome out) {
    List<Map<String, Object>> shown = new ArrayList<>();
    for (Map<String, Object> id : batch) {
      Map<String, Object> row = new LinkedHashMap<>();
      ids.forEach((field, path) -> row.put(path, id.get(field)));
      shown.add(row);
    }
    List<Map<String, Object>> found = query.load(shown, view.table.columns(paths));
    List<Map<String, Object>> still = new ArrayList<>();
    for (int i = 0; i < batch.size(); i++) {
      if (found.get(i) == null) {
        out.skipped.add(entry(batch.get(i), "stale"));
      } else {
        still.add(batch.get(i));
      }
    }
    return still;
  }

  private static Map<String, Object> entry(Map<String, Object> id, String reason) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", id);
    out.put("reason", reason);
    return out;
  }

  /** What came of all batches so far. */
  private static final class Outcome {
    private final List<Object> skipped = new ArrayList<>();
    private final List<Object> failed = new ArrayList<>();
    private final List<String> messages = new ArrayList<>();
    private int processed;
    private boolean ran;
    private Object aborted;

    void add(Batch done, List<Map<String, Object>> batch) {
      ran |= done.ran();
      if (done.message() != null) {
        messages.add(done.message());
      }
      Map<String, Object> failure = done.failure();
      if (failure != null) {
        for (Map<String, Object> id : batch) {
          Map<String, Object> entry = entry(id, null);
          entry.putAll(failure);
          failed.add(entry);
        }
        aborted = Map.of("status", failure.get("status"), "message", failure.get("reason"));
      } else if (done.summary() == null) {
        batch.forEach(id -> failed.add(entry(id, "not run")));
      } else {
        processed += ((Number) done.summary().get("processed")).intValue();
        skipped.addAll((Collection<?>) done.summary().get("skipped"));
        failed.addAll((Collection<?>) done.summary().get("failed"));
        aborted = done.summary().get("aborted");
      }
    }

    Map<String, Object> summary(int matched) {
      Map<String, Object> out = ActionRun.summary(matched, processed, skipped, failed);
      if (aborted != null) {
        out.put("aborted", aborted);
      }
      if (!messages.isEmpty()) {
        out.put("messages", List.copyOf(messages));
        out.put("message", String.join("\n", new LinkedHashSet<>(messages)));
      }
      return out;
    }
  }
}
