package dev.atscript.db;

import dev.atscript.ValidationException;
import java.lang.System.Logger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.function.Function;

/**
 * The rows of an action in batches, so that any number of them can be run:
 *
 * <pre>{@code
 * for (List<ActionRow> batch : target.batches()) {
 *   orders.close(batch.stream().map(row -> row.integer("id")).toList());
 * }
 * return target.summary();
 * }</pre>
 *
 * <p>Rows that cannot have the action are left out and told in the summary.
 */
public final class ActionTarget {
  private static final Logger LOG = System.getLogger(ActionTarget.class.getName());

  private final ActionRun run;
  private final List<Map<String, Object>> ids;
  private final List<Map<String, Object>> skipped = new ArrayList<>();
  private final List<Map<String, Object>> failed = new ArrayList<>();
  private final Set<String> failedKeys = new HashSet<>();
  private final Set<String> handed = new HashSet<>();
  private final Set<Object> logged = new HashSet<>();
  private Function<Throwable, Map<String, Object>> answers = ActionTarget::answer;
  private int processed;
  private boolean iterated;

  /** The batch the handler has, and where the next one starts. */
  private List<ActionRow> held = List.of();

  private int next;

  ActionTarget(ActionRun run, List<Map<String, Object>> ids) {
    this.run = run;
    this.ids = ids;
  }

  /**
   * How the server answers a request that fails with an exception: {@code statusCode}, {@code
   * message} and perhaps a {@code code}. The summary tells a failed row so; null for one that is a
   * fault of the server.
   */
  public void answers(Function<Throwable, Map<String, Object>> answers) {
    this.answers =
        error -> {
          Map<String, Object> own = answers.apply(error);
          return own == null ? answer(error) : own;
        };
  }

  private static Map<String, Object> answer(Throwable error) {
    if (error instanceof RequestException refused) {
      return refused.body();
    }
    if (error instanceof ValidationException invalid) {
      return Map.of("statusCode", 400, "message", invalid.getMessage());
    }
    // (what happened inside is for the log, not for clients)
    return Map.of("statusCode", 500, "message", "Internal Server Error");
  }

  /** How many rows the client named. */
  public int matched() {
    return run.sent.count(ids);
  }

  /** The rows that can have the action, each batch checked when its turn comes. To be read once. */
  public Iterable<List<ActionRow>> batches() {
    return () -> {
      if (iterated) {
        throw new IllegalStateException("The batches of a target can be read once");
      }
      iterated = true;
      return new Batches();
    };
  }

  private final class Batches implements Iterator<List<ActionRow>> {
    private List<ActionRow> ready = List.of();

    @Override
    public boolean hasNext() {
      if (ready.isEmpty()) {
        held = List.of();
      }
      TableAction.QueryTarget sizes = run.action.queryTarget;
      int size = sizes == null ? 500 : sizes.batchSize();
      while (ready.isEmpty() && next < ids.size()) {
        int end = Math.min(next + size, ids.size());
        List<ActionRow> passed = new ArrayList<>();
        List<ActionRun.Refused> refused = new ArrayList<>();
        run.gate(ids.subList(next, end), passed, refused);
        refused.forEach(row -> skipped.add(row.entry()));
        next = end;
        ready = List.copyOf(passed);
      }
      return !ready.isEmpty();
    }

    @Override
    public List<ActionRow> next() {
      if (!hasNext()) {
        throw new NoSuchElementException();
      }
      held = ready;
      ready = List.of();
      processed += run.sent.count(held.stream().map(row -> row.given).toList());
      held.forEach(row -> handed.add(RowIds.text(row.given)));
      return held;
    }
  }

  /** Reports a row the handler could not run. The first report of a row stands. */
  public void fail(ActionRow row, String reason) {
    if (failedKeys.add(RowIds.text(row.given))) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("id", row.given);
      if (reason != null) {
        entry.put("reason", reason);
      }
      failed.add(entry);
    }
  }

  /** As {@link #fail(ActionRow, String)}, with what the server answers to this exception. */
  public void fail(ActionRow row, Throwable error) {
    if (failedKeys.add(RowIds.text(row.given))) {
      failed.add(failure(row.given, reason(error)));
    }
  }

  private static Map<String, Object> failure(Map<String, Object> id, Map<String, Object> reason) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("id", id);
    entry.putAll(reason);
    return entry;
  }

  private Map<String, Object> reason(Throwable error) {
    Map<String, Object> body = answers.apply(error);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("reason", body.get("message"));
    out.put("status", body.get("statusCode"));
    if (body.get("code") instanceof String code) {
      out.put("code", code);
    }
    // (rows that fail together have one cause: it is told once)
    if ((((Number) body.get("statusCode")).intValue() >= 500 || error.getCause() != null
            && error instanceof RequestException)
        && logged.add(List.of(error.getClass(), String.valueOf(error.getMessage())))) {
      LOG.log(Logger.Level.ERROR, "Action \"" + run.action.name + "\" failed", error);
    }
    return out;
  }

  /** What happened so far. */
  public Map<String, Object> summary() {
    List<Map<String, Object>> told = run.sent.told(failed);
    return ActionRun.summary(
        matched(), Math.max(0, processed - told.size()), run.sent.told(skipped), told);
  }

  /**
   * What to answer when the handler ends with an exception: which rows were run before it, which had
   * no turn, and that it was {@code aborted}. Null when no row had been run: then the exception is the
   * answer.
   */
  public Map<String, Object> abort(Throwable error) {
    if (processed == 0) {
      return null;
    }
    Map<String, Object> reason = reason(error);
    Set<String> last = new HashSet<>();
    held.forEach(row -> last.add(RowIds.text(row.given)));
    Map<String, Map<String, Object>> failures = byId(failed);
    Map<String, Map<String, Object>> skips = byId(skipped);
    List<Map<String, Object>> outFailed = new ArrayList<>();
    List<Map<String, Object>> outSkipped = new ArrayList<>();
    List<Map<String, Object>> done = new ArrayList<>();
    for (int i = 0; i < ids.size(); i++) {
      Map<String, Object> id = ids.get(i);
      String key = RowIds.text(id);
      if (i >= next) {
        outFailed.add(failure(id, Map.of("reason", "not run")));
      } else if (failures.containsKey(key)) {
        outFailed.add(failures.get(key));
      } else if (last.contains(key)) {
        outFailed.add(failure(id, reason));
      } else if (skips.containsKey(key)) {
        outSkipped.add(skips.get(key));
      } else if (handed.contains(key)) {
        done.add(id);
      }
    }
    Map<String, Object> out =
        ActionRun.summary(
            matched(), run.sent.count(done), run.sent.told(outSkipped), run.sent.told(outFailed));
    out.put(
        "aborted", Map.of("status", reason.get("status"), "message", reason.get("reason")));
    return out;
  }

  private static Map<String, Map<String, Object>> byId(List<Map<String, Object>> entries) {
    Map<String, Map<String, Object>> out = new HashMap<>();
    entries.forEach(entry -> out.putIfAbsent(RowIds.text(Values.object(entry.get("id"))), entry));
    return out;
  }
}
