package dev.atscript.db;

import dev.atscript.AtType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One request to run an action, checked: what its handler works with. When {@link #reply} is set,
 * the answer is known already and the handler is not called.
 */
public final class ActionRun {
  private static final String NO_ID =
      "Expected \"ids\": the row's identifier object, as in { \"ids\": { \"id\": 1 } }";
  private static final String NO_IDS =
      "Expected \"ids\": an array of identifier objects, as in"
          + " { \"ids\": [{ \"id\": 1 }, { \"id\": 2 }] }";

  final TableActions on;
  final TableAction action;
  private final Object body;
  private final ReadRules reads;
  private final ActionRules rules;

  /** Whether rows that cannot have the action are left out, even when none is left. */
  private final boolean skips;

  /** The rows of this request, and of those the ones this action is for. */
  private final Condition overlay;

  private final Condition scope;
  private final Map<String, Object> seen;

  /** The rows a query named; null when the client sent ids. */
  private QueryRows query;

  /** The ids by the fields the client named, but for the rows that were skipped. */
  private List<Map<String, Object>> given = List.of();

  /** Those the client sent, where rows have others now. */
  SentIds sent = SentIds.SAME;

  private List<ActionRow> rows;
  private int matched;
  private final List<Map<String, Object>> skipped = new ArrayList<>();
  private ActionTarget target;
  private Map<String, Object> reply;

  ActionRun(
      TableActions on,
      TableAction action,
      Object body,
      ReadRules reads,
      ActionRules rules,
      boolean skips) {
    this.skips = skips;
    this.on = on;
    this.action = action;
    this.body = body;
    this.reads = reads;
    this.rules = rules;
    boolean table = action.level == TableAction.Level.TABLE;
    this.seen = table ? null : reads.scope();
    this.overlay = table ? Condition.ALL : on.source.within(seen);
    this.scope = table ? Condition.ALL : on.source.within(rules.scope(action.name));
  }

  ActionRun prepare() {
    switch (action.level) {
      case ROW -> {
        given = now(List.of(on.ids.one(ids(NO_ID), reads)));
        if (checks()) {
          row();
        }
      }
      case ROWS -> {
        if (body().containsKey("query")) {
          query = query();
          given = query.ids();
        } else {
          given = now(on.ids.many(ids(NO_IDS), action.maxIds, reads));
        }
        matched = sent.count(given);
        if (query != null && query.dryRun()) {
          reply = Map.of("matched", matched);
        } else if (query != null && matched == 0) {
          reply = summary();
        } else if (action.batches) {
          target = new ActionTarget(this, given);
        } else if (query != null || checks()) {
          rows();
          reply = skips && given.isEmpty() ? summary() : null;
        }
      }
      default -> {}
    }
    return this;
  }

  /** The ids the rows have now. */
  private List<Map<String, Object>> now(List<Map<String, Object>> ids) {
    List<Map<String, Object>> now =
        on.ids.now(
            ids,
            new RowIdUse(RowIdUse.Purpose.ACTION, action.name, action.level, seen),
            reads);
    if (now == ids) {
      return ids;
    }
    sent = SentIds.of(ids, now);
    return SentIds.distinct(now);
  }

  private QueryRows query() {
    if (body().containsKey("ids")) {
      throw QueryRows.invalid(action.name, "`ids` and `query` cannot be combined");
    }
    if (action.queryTarget == null) {
      throw QueryRows.invalid(
          action.name, "Action \"" + action.name + "\" does not accept a query target");
    }
    List<String> key = on.table.preferredId();
    return QueryRows.of(
        new QueryRows.Ask(
            on,
            action.name,
            action.maxRows(),
            action.maxIds,
            reads,
            overlay,
            key.isEmpty() ? on.table.primaryKey() : key,
            List.of(),
            List.of()),
        body().get("query"));
  }

  private Object ids(String missing) {
    if (!body().containsKey("ids")) {
      throw RequestException.badIds(List.of(RequestException.entry("", missing, null, null)));
    }
    return body().get("ids");
  }

  private Map<String, Object> body() {
    if (body == null) {
      return Map.of();
    }
    if (!(body instanceof Map)) {
      String message = "Action body must be an object of shape { ids?, input?, query? }";
      throw RequestException.badIds(List.of(RequestException.entry("", message, null, null)));
    }
    return Values.object(body);
  }

  /** Whether some ids may name rows this action cannot have. */
  private boolean checks() {
    return action.refuse != null
        || action.loads
        || overlay != Condition.ALL
        || scope != Condition.ALL
        || on.table.owned() && OwnedValues.bound(on.source.owner);
  }

  /** The ids of the rows, by the fields the client named. */
  List<Map<String, Object>> given() {
    return given;
  }

  // ── For the handler ───────────────────────────────────────────────────────

  /** What programs call the action. */
  public String name() {
    return action.name;
  }

  /** The answer when there is nothing to run, else null. */
  public Map<String, Object> reply() {
    return reply;
  }

  /** What the client sent as {@code input}, as plain values; null for nothing. */
  public Object input() {
    return body().get("input");
  }

  /**
   * What the client sent as {@code input}.
   *
   * @throws dev.atscript.ValidationException when it does not match the type
   */
  public <T> T input(AtType<T> type) {
    return type.parse(input() == null ? Map.of() : input());
  }

  /** The id of the row, by the fields clients address rows by. */
  public Map<String, Object> id() {
    return byPreferred() ? given.get(0) : row().id();
  }

  /** The ids of the rows, by the fields clients address rows by. */
  public List<Map<String, Object>> ids() {
    return byPreferred() ? given : rows().stream().map(ActionRow::id).toList();
  }

  /** Whether the client used that key: it may use any other one. */
  private boolean byPreferred() {
    List<String> preferred = on.table.preferredId();
    return preferred.isEmpty()
        || given.stream()
            .allMatch(id -> id.size() == preferred.size() && id.keySet().containsAll(preferred));
  }

  /** The row, with the fields the action names. */
  public ActionRow row() {
    if (rows == null) {
      Map<String, Object> id = given.get(0);
      on.source.values(id);
      Set<AtColumn> read = new LinkedHashSet<>(columns());
      read.addAll(on.table.columns(List.copyOf(id.keySet())));
      Map<String, Object> found =
          on.first(
              on.source.where(id, ReadRules.ALL, null).and(overlay).and(scope), List.copyOf(read));
      if (found == null) {
        throw RequestException.notFound();
      }
      ActionRow row = row(id, found);
      String reason = action.refuse == null ? null : action.refuse.apply(row);
      if (reason != null) {
        throw RequestException.refusedRow(action.name, sent.of(id), reason);
      }
      rows = List.of(row);
    }
    return rows.get(0);
  }

  /** The rows, with the fields the action names; those that are skipped are not among them. */
  public List<ActionRow> rows() {
    if (rows == null) {
      List<ActionRow> passed = new ArrayList<>();
      List<Refused> refused = new ArrayList<>();
      gate(given, passed, refused);
      boolean fails =
          action.skips
              ? passed.isEmpty() && (action.refuse != null || !refused.isEmpty())
              : !refused.isEmpty();
      refused = sent.told(refused, Refused::id, Refused::by);
      if (fails && !skips) {
        throw RequestException.refusedRows(
            action.name,
            refused.stream().map(Refused::id).toList(),
            // (a row that changed meanwhile is refused as one that is not there)
            refused.stream().map(row -> row.stale ? "" : row.reason).toList());
      }
      refused.forEach(row -> skipped.add(row.entry()));
      rows = List.copyOf(passed);
      given = rows.stream().map(row -> row.given).toList();
    }
    return rows;
  }

  /** Whether the rows are to be taken from {@link #target}. */
  public boolean batches() {
    return target != null;
  }

  /** The rows in batches, for an action made {@link TableAction.Builder#inBatches}. */
  public ActionTarget target() {
    if (target == null) {
      throw new IllegalStateException(
          "Action \"" + action.name + "\" does not take its rows in batches");
    }
    return target;
  }

  /**
   * How many rows the client named, were run, skipped or failed: what an action on several rows
   * answers, as clients read it.
   */
  public Map<String, Object> summary() {
    return target != null
        ? target.summary()
        : summary(matched, sent.count(given), skipped, List.of());
  }

  static Map<String, Object> summary(int matched, int processed, List<?> skipped, List<?> failed) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("matched", matched);
    out.put("processed", processed);
    out.put("skipped", List.copyOf(skipped));
    out.put("failed", List.copyOf(failed));
    return out;
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  /** A row that cannot have the action; stale when it was named by a query it no longer meets. */
  record Refused(Map<String, Object> id, String reason, boolean stale) {
    Refused by(Map<String, Object> other) {
      return new Refused(other, reason, stale);
    }

    /** What a summary tells of it. */
    Map<String, Object> entry() {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("id", id);
      if (stale || !reason.isEmpty()) {
        out.put("reason", stale ? "stale" : reason);
      }
      return out;
    }
  }

  private ActionRow row(Map<String, Object> id, Map<String, Object> found) {
    return new ActionRow(id, found, on.table.preferredId(), action.fields);
  }

  /** The fields of the id, and those the action names. */
  private List<AtColumn> columns() {
    Set<AtColumn> out =
        new LinkedHashSet<>(
            TableActions.columns(on.table, on.table.preferredId(), ReadRules.ALL));
    out.addAll(TableActions.columns(on.table, action, reads, rules));
    return List.copyOf(out);
  }

  /** Tells the rows that can have the action from those that cannot. */
  void gate(List<Map<String, Object>> ids, List<ActionRow> passed, List<Refused> refused) {
    if (ids.isEmpty()) {
      return;
    }
    List<AtColumn> columns = columns();
    List<Map<String, Object>> found =
        query == null
            ? on.ids.find(ids, scope.and(overlay), columns, null)
            : query.load(ids, columns);
    // (of a row that is gone it matters whether the query or the action leaves it out)
    boolean apart = query != null && scope != Condition.ALL && !found.stream().allMatch(Objects::isNull);
    List<Map<String, Object>> inside = apart ? on.ids.find(ids, scope, List.of(), null) : found;
    for (int i = 0; i < ids.size(); i++) {
      Map<String, Object> id = ids.get(i);
      if (inside.get(i) == null || found.get(i) == null) {
        refused.add(new Refused(id, "", query != null && found.get(i) == null));
        continue;
      }
      ActionRow row = row(id, found.get(i));
      String reason = action.refuse == null ? null : action.refuse.apply(row);
      if (reason == null) {
        passed.add(row);
      } else {
        refused.add(new Refused(id, reason, false));
      }
    }
  }
}
