package dev.atscript.workflow;

import dev.atscript.db.RequestException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Starts workflows for clients and goes on with those that wait. It speaks the language of {@code
 * @atscript/moost-wf}: the form of {@code @atscript/vue-wf} is its client. Immutable, and may be shared
 * between threads.
 */
public final class WorkflowTrigger {
  private static final System.Logger LOG = System.getLogger(WorkflowTrigger.class.getName());

  /** Where the token of a request may be. */
  public enum TokenPlace {
    BODY,
    QUERY,
    COOKIE
  }

  /** What an answer is about. {@code outlet} is null for a workflow that is over. */
  public record About(String flow, String outlet, Object context) {}

  /** When a link is over: noted for tokens that went to someone else, by {@link #mint} or an outlet. */
  private static final String MINTED = "__wfMintedExpiry";

  /** The step it waits at, and what it is kept with: a state is no other step's, nor another strategy's. */
  private static final String STEP = "__wfStep";

  private static final String KEPT_IN = "__wfKeptIn";

  /** What the client asked for at the start, for a token that comes from a cookie. */
  private static final String REQUESTED = "__wfRequestedId";

  private static final int LONGEST_ID = 256;

  private static final String RESTORES = "restores";
  private static final String OUTLET = "outlet";
  /** What is told of a workflow that waits, and an outlet that says nothing. */
  private static final Map<String, Object> ELSEWHERE = Map.of("waiting", true);

  private static final List<String> MARKERS =
      List.of("inputRequired", "finished", "error", "sent", OUTLET);

  private final Workflows workflows;
  private final Map<String, StateStrategy> strategies;
  private final Function<String, String> strategyOf;
  private final Map<String, Outlet> outlets;
  private final Set<String> allowed;
  private final Set<String> startOnly;
  private final Set<String> resumeOnly;
  private final Set<String> blocked;
  private final boolean listed;
  private final List<TokenPlace> places;
  private final boolean cookies;
  private final boolean secureCookies;
  private final String tokenName;
  private final String idName;
  private final BiFunction<String, Map<String, Object>, Object> contexts;
  private final Predicate<Throwable> restores;
  private final int maxRestores;
  private final BiConsumer<StoredState, String> beforeResume;
  private final BiConsumer<StoredState, Pause> beforeKeep;
  private final BiFunction<Object, About, Object> answers;
  private final UnaryOperator<Supplier<Object>> around;
  private final Supplier<WorkflowTexts> texts;

  private WorkflowTrigger(Builder from) {
    workflows = from.workflows;
    strategies = Map.copyOf(from.strategies);
    strategyOf = from.strategyOf;
    outlets = Map.copyOf(from.outlets);
    allowed = from.allowed == null ? null : from.known(from.allowed);
    startOnly = from.known(from.startOnly);
    resumeOnly = from.known(from.resumeOnly);
    blocked = from.known(from.blocked);
    listed =
        allowed != null || !startOnly.isEmpty() || !resumeOnly.isEmpty() || !blocked.isEmpty();
    places = from.places;
    cookies = from.cookies;
    secureCookies = from.secureCookies;
    tokenName = from.tokenName;
    idName = from.idName;
    contexts = from.contexts;
    restores = from.restores;
    maxRestores = from.maxRestores;
    beforeResume = from.beforeResume;
    beforeKeep = from.beforeKeep;
    answers = from.answers;
    around = from.around;
    texts = from.texts;
  }

  public static Builder of(Workflows workflows) {
    return new Builder(workflows);
  }

  // ── Refusals ──────────────────────────────────────────────────────────────

  private static RequestException missing(String token, String id) {
    return RequestException.refused(
        400, "Bad Request", "Missing " + token + " (state token) or " + id + " (workflow ID)",
        "WF_MISSING", Map.of());
  }

  private static RequestException gone(String code, String message) {
    return RequestException.refused(410, "Gone", message, code, Map.of());
  }

  private static RequestException expired() {
    return gone("WF_EXPIRED", "Invalid or expired workflow state");
  }

  private static RequestException unknownToken() {
    return gone("WF_INVALID_TOKEN", "Invalid workflow state token");
  }

  /** @param id what the client called the workflow, or null: then it is not told */
  private RequestException forbidden(String flow, String id, Set<String> own, Set<String> other) {
    String reason =
        blocked.contains(flow)
            ? "blocked"
            : other.contains(flow)
                    || allowed != null && !allowed.contains(flow) && !own.contains(flow)
                ? "not-allowed"
                : null;
    if (reason == null) {
      return null;
    }
    Map<String, Object> params = new LinkedHashMap<>();
    if (id != null) {
      params.put(idName, id);
    }
    params.put("reason", reason);
    return RequestException.forbidden(
        (id == null ? "Workflow" : "Workflow '" + id + "'")
            + (reason.equals("blocked") ? " is blocked" : " is not allowed"),
        "WF_FORBIDDEN",
        params);
  }

  // ── A request ─────────────────────────────────────────────────────────────

  /**
   * Starts the workflow the request names, or goes on with the one it has the token of.
   *
   * @throws RequestException for a request that is refused, with the status and the answer. What a step
   *     throws reaches the caller as it is
   */
  public WorkflowAnswer handle(WorkflowRequest request) {
    Asked asked = new Asked(request);
    Object body = around.apply(asked::answer).get();
    // (only now, when nothing can fail any more, the browser gets a token or loses one)
    List<WorkflowCookie> set = new ArrayList<>(asked.finished);
    if (asked.newCookie != null) {
      set.add(cookie(asked.newCookie, null));
    } else if (asked.dropsCookie && set.stream().noneMatch(one -> one.name().equals(tokenName))) {
      set.add(cookie("", Duration.ZERO));
    }
    return new WorkflowAnswer(body, set);
  }

  private WorkflowCookie cookie(String value, Duration maxAge) {
    return new WorkflowCookie(tokenName, value, maxAge, "/", true, secureCookies, "Strict");
  }

  private static boolean empty(Object value) {
    return value == null
        || value.equals("")
        || Boolean.FALSE.equals(value)
        || value instanceof Number number && number.doubleValue() == 0;
  }

  /** One request. */
  private final class Asked {
    private final Map<String, Object> body;
    private final Object token;
    private final Object id;

    /** Whether the token is the one of the cookie. */
    private final boolean fromCookie;

    /** Whether nobody but the browser sent a token: it does with every request, also those of others. */
    private final boolean cookieOnly;

    /** Whether such a request names a workflow too: the token counts only if it is of that one. */
    private final boolean maybeStart;

    private List<WorkflowCookie> finished = List.of();
    private String newCookie;
    private boolean dropsCookie;

    /** The token as the strategy knows it, once it was used. */
    private String used;

    private String usedStrategy;
    private Map<String, Object> usedMeta = Map.of();

    // The state this request has kept
    private StateStrategy keptIn;
    private String kept;

    /** Whether it is out of our hands: someone has the new token. */
    private boolean told;

    Asked(WorkflowRequest request) {
      body = request.body() == null ? Map.of() : request.body();
      Map<TokenPlace, Object> found = new LinkedHashMap<>();
      for (TokenPlace place : places) {
        Object there =
            switch (place) {
              case BODY -> body.get(tokenName);
              case QUERY -> request.query().apply(tokenName);
              case COOKIE -> request.cookie().apply(tokenName);
            };
        if (!empty(there)) {
          found.put(place, there);
        }
      }
      token = found.isEmpty() ? null : found.values().iterator().next();
      Object named = body.get(idName);
      id = named == null ? request.query().apply(idName) : named;
      fromCookie = cookies && token != null && token.equals(request.cookie().apply(tokenName));
      cookieOnly = found.keySet().equals(Set.of(TokenPlace.COOKIE));
      maybeStart = cookieOnly && id != null && !id.equals("");
    }

    Object answer() {
      // (it may be asked twice, as when a transaction is done again)
      finished = List.of();
      newCookie = null;
      dropsCookie = false;
      used = null;
      usedStrategy = null;
      usedMeta = Map.of();
      keptIn = null;
      kept = null;
      told = false;
      if (token != null) {
        try {
          return wrapped(resume());
        } catch (Dead dead) {
          if (!maybeStart && !dead.elsewhere) {
            throw dead.refusal;
          }
        }
      }
      if (id == null || id.equals("")) {
        throw missing(tokenName, idName);
      }
      if (!(id instanceof String name)) {
        throw RequestException.refused(
            400, "Bad Request", "Invalid workflow ID", "WF_INVALID", Map.of());
      }
      return wrapped(start(name));
    }

    /** An answer of the app's own is told from one of a workflow that goes on. */
    private static Object wrapped(Object body) {
      if (!(body instanceof Map<?, ?> map)
          || map.equals(ELSEWHERE)
          || MARKERS.stream().anyMatch(map::containsKey)) {
        return body;
      }
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("finished", true);
      map.forEach((key, value) -> out.put((String) key, value));
      return out;
    }

    private Object start(String name) {
      Workflows.Definition<?> flow = workflows.flow(name);
      if (flow == null) {
        throw RequestException.refused(
            404,
            "Not Found",
            "Workflow '" + name + "' not found",
            "WF_NOT_FOUND",
            Map.of("params", Map.of(idName, name)));
      }
      RequestException refusal = forbidden(flow.id(), name, startOnly, resumeOnly);
      if (refusal != null) {
        throw refusal;
      }
      try {
        return begin(flow, name);
      } catch (Throwable e) {
        discard();
        throw e;
      }
    }

    private <C> Object begin(Workflows.Definition<C> flow, String name) {
      C context = first(flow, contexts.apply(flow.id(), body));
      StepRun<C> run = new StepRun<>(workflows, flow, context, body.get("input"));
      run.strategy = strategyOf.apply(flow.id());
      usedMeta = requested(name);
      return settle(run, go(run, List.of()));
    }

    private Object resume() {
      int dot = token instanceof String text ? text.indexOf('.') : -1;
      String text = dot > 0 ? (String) token : "";
      StateStrategy strategy = dot > 0 ? strategies.get(text.substring(0, dot)) : null;
      if (strategy == null || dot == text.length() - 1) {
        throw new Dead(unknownToken());
      }
      String raw = text.substring(dot + 1);
      String name = text.substring(0, dot);
      if (listed || maybeStart || beforeResume != null) {
        // (before it is used up: one that is refused here is still good where it belongs)
        StateStrategy.Kept seen = strategy.look(raw);
        flow(seen, name);
        if (beforeResume != null) {
          beforeResume.accept(seen.state(), name);
        }
      }
      StateStrategy.Kept taken = strategy.take(raw);
      Workflows.Definition<?> flow = flow(taken, name);
      used = raw;
      usedStrategy = name;
      usedMeta = taken.state().meta();
      try {
        return goOn(flow, taken.state(), name);
      } catch (Throwable e) {
        if (!told) {
          discard();
          if (restores != null && !(keptIn != null && raw.equals(kept))) {
            restore(strategy, raw, taken, e);
          }
        }
        throw e;
      }
    }

    /** The workflow of a state, which this trigger may go on with. */
    private Workflows.Definition<?> flow(StateStrategy.Kept kept, String strategy) {
      Workflows.Definition<?> flow = kept == null ? null : workflows.flow(kept.state().flow());
      if (flow == null) {
        throw new Dead(expired());
      }
      Map<String, Object> noted = kept.state().meta();
      if (!noted.getOrDefault(KEPT_IN, strategy).equals(strategy)
          || noted.get(STEP) instanceof String step && !step.equals(flow.stepAt(kept.state().indexes()))) {
        // (the app has changed since, and has another step in this place)
        throw new Dead(expired());
      }
      RequestException refusal = forbidden(flow.id(), null, resumeOnly, startOnly);
      if (refusal != null) {
        if (cookieOnly) {
          throw new Dead(refusal, true);
        }
        throw refusal;
      }
      if (maybeStart && !isOf(noted.get(REQUESTED), flow)) {
        // (a cookie of another workflow does not keep this one from being started)
        throw new Dead(expired());
      }
      return flow;
    }

    /** Whether what is asked for now is what the state was started with. */
    private boolean isOf(Object requested, Workflows.Definition<?> flow) {
      if (!(id instanceof String now)) {
        return false;
      }
      // (a state of an older server, or a very long id: by the workflow it is)
      return requested instanceof String before
          ? plain(now).equals(plain(before))
          : workflows.flow(now) == flow;
    }

    private static String plain(String id) {
      return id.replaceFirst("^/+", "");
    }

    private <C> Object goOn(Workflows.Definition<C> flow, StoredState state, String strategy) {
      C context = workflows.mapper.read(state.context(), flow.flow().context);
      // (who asks for a workflow by its name does not know of the one behind the cookie: what they sent is
      // no answer to its form)
      StepRun<C> run = new StepRun<>(workflows, flow, context, maybeStart ? null : body.get("input"));
      run.resumed = true;
      run.strategy = strategy;
      return settle(run, go(run, state.indexes()));
    }

    private void discard() {
      if (told || keptIn == null || kept.equals(used)) {
        return;
      }
      try {
        keptIn.take(kept);
      } catch (RuntimeException e) {
        LOG.log(System.Logger.Level.ERROR, "The state of a request that failed stays behind", e);
      }
    }

    private void restore(
        StateStrategy strategy, String raw, StateStrategy.Kept taken, Throwable failure) {
      try {
        int before =
            taken.state().meta().get(RESTORES) instanceof Number number ? number.intValue() : 0;
        long over = taken.expiresAt();
        if (!restores.test(failure)
            || before >= maxRestores
            || over != 0 && over <= System.currentTimeMillis()
            || strategy.look(raw) != null) {
          return;
        }
        Map<String, Object> meta = new LinkedHashMap<>(taken.state().meta());
        meta.put(RESTORES, before + 1);
        StoredState state = taken.state();
        strategy.keep(
            new StoredState(state.flow(), state.context(), state.indexes(), meta),
            over == 0 ? -1 : over,
            raw);
      } catch (RuntimeException e) {
        LOG.log(
            System.Logger.Level.ERROR, "The state of a workflow that failed was not restored", e);
      }
    }

    private <C> Object settle(StepRun<C> run, Engine.Outcome outcome) {
      Object context = workflows.mapper.write(run.context());
      WorkflowTexts told = texts.get();
      if (outcome.pause() == null) {
        // (the token is worth nothing any more)
        dropsCookie = fromCookie && used != null;
        Map<String, Object> value;
        if (run.finish == null) {
          value = new LinkedHashMap<>();
          value.put("finished", true);
        } else {
          value = run.finish.value(workflows.mapper, told);
          finished = List.copyOf(run.finish.cookies());
        }
        return answers.apply(value, new About(run.flow(), null, context));
      }
      Pause pause = outcome.pause().of(run, context, told);
      return wait(run, outcome.indexes(), context, pause);
    }

    private Object wait(StepRun<?> run, List<Integer> indexes, Object context, Pause pause) {
      String flow = run.flow();
      Outlet outlet = outlets.get(pause.outlet());
      if (outlet == null) {
        throw RequestException.refused(
            500,
            "Internal Server Error",
            "Unknown outlet: '" + pause.outlet() + "'",
            "WF_UNKNOWN_OUTLET",
            Map.of("params", Map.of(OUTLET, pause.outlet())));
      }
      StateStrategy strategy = strategy(pause.strategy());
      // (the token stays the same as long as the same client has it: a page can be loaded again)
      boolean same =
          pause.strategy().equals(usedStrategy) && !outlet.elsewhere() && !pause.renewed();
      Map<String, Object> meta = meta(usedMeta, pause.outlet(), run);
      long over = pause.expiresAt(strategy);
      if (same) {
        if (restores != null && usedMeta.get(RESTORES) instanceof Number count) {
          meta.put(RESTORES, count);
        }
        if (usedMeta.get(MINTED) instanceof Number limit && limit.longValue() > 0) {
          // (a form that is asked for again does not make a link last longer)
          meta.put(MINTED, limit);
          over = over == 0 ? limit.longValue() : Math.min(over, limit.longValue());
        }
      } else if (outlet.elsewhere()) {
        over = strategy.over(over);
        if (over > 0) {
          meta.put(MINTED, over);
        } else {
          over = -1;
        }
      }
      StoredState state = new StoredState(flow, context, indexes, meta);
      if (beforeKeep != null) {
        beforeKeep.accept(state, pause);
      }
      String raw = strategy.keep(state, over, same ? used : null);
      keptIn = strategy;
      kept = raw;
      String whole = pause.strategy() + "." + raw;
      Object delivered = outlet.tell(pause, whole);
      told = outlet.elsewhere();
      Object value = delivered == null ? ELSEWHERE : delivered;
      value = answers.apply(value, new About(flow, pause.outlet(), context));
      if (told) {
        dropsCookie = fromCookie && used != null;
      } else if (cookies) {
        newCookie = whole;
      } else if (delivered instanceof Map && value instanceof Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, item) -> out.put((String) key, item));
        out.put(tokenName, whole);
        return out;
      }
      return value;
    }
  }

  /** A token that leads to nothing. */
  private static final class Dead extends RuntimeException {
    private static final long serialVersionUID = 1;
    private final RequestException refusal;

    /** Whether it is good, but somewhere else: here it is as if there were none. */
    private final boolean elsewhere;

    Dead(RequestException refusal) {
      this(refusal, false);
    }

    Dead(RequestException refusal, boolean elsewhere) {
      super(null, null, false, false);
      this.refusal = refusal;
      this.elsewhere = elsewhere;
    }
  }

  private StateStrategy strategy(String name) {
    StateStrategy out = strategies.get(name);
    if (out == null) {
      throw new IllegalStateException(
          "Nothing keeps states under the name \"" + name + "\"; there are " + strategies.keySet());
    }
    return out;
  }

  private static Map<String, Object> requested(String id) {
    return id.length() > LONGEST_ID ? Map.of() : Map.of(REQUESTED, id);
  }

  /** What the app noted about a state, and where it waits now. */
  private static Map<String, Object> meta(
      Map<String, Object> noted, String outlet, StepRun<?> run) {
    Map<String, Object> out = new LinkedHashMap<>(noted);
    out.keySet()
        .removeIf(key -> key.equals(RESTORES) || key.startsWith("__wf") && !key.equals(REQUESTED));
    out.put(OUTLET, outlet);
    out.put(STEP, run.step);
    out.put(KEPT_IN, run.strategy);
    return out;
  }

  private <C> C first(Workflows.Definition<C> flow, Object given) {
    // (a copy: what the app gives may be shared, and steps change it)
    return workflows.mapper.read(
        given == null ? Map.of() : workflows.mapper.write(given), flow.flow().context);
  }

  private static <C> Engine.Outcome go(StepRun<C> run, List<Integer> indexes) {
    try {
      return Engine.go(run, indexes);
    } catch (Exception e) {
      throw WorkflowTrigger.<RuntimeException>asIs(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static <E extends Throwable> E asIs(Throwable e) throws E {
    throw (E) e;
  }

  // ── Without a request ─────────────────────────────────────────────────────

  /**
   * A workflow the app has started.
   *
   * @param token for the link that goes on with it; null for one that is over already
   * @param expiresAt when it is over, in milliseconds; 0 for never
   */
  public record Minted(String token, long expiresAt) {
    /** (without the token: who reads a log could use it) */
    @Override
    public String toString() {
      return "Minted[expiresAt=" + expiresAt + "]";
    }
  }

  /**
   * Starts a workflow that someone else goes on with, as an invitation, and gives the token for the
   * link. Nothing is sent, and the access lists are not asked.
   *
   * <p>The link works once: the workflow starts in the strategy {@link Builder#startIn} says, or, when
   * tokens of that one are not used up, in the one of the trigger whose tokens are.
   *
   * @param context what it knows at first: an object of its class, or a map
   * @param time how long the link is good, or null for what the step says, or else the default
   * @throws IllegalStateException when there is no such strategy, or several
   */
  public Minted mint(String id, Object context, Duration time) {
    Workflows.Definition<?> flow = known(id);
    String start = strategyOf.apply(flow.id());
    if (!strategy(start).once()) {
      List<String> once =
          strategies.entrySet().stream()
              .filter(one -> one.getValue().once())
              .map(Map.Entry::getKey)
              .toList();
      if (once.size() != 1) {
        throw new IllegalStateException(
            "A link to \"" + flow.id() + "\" would work again and again: its state is in the token."
                + (once.isEmpty()
                    ? " Give the trigger a HeldStates"
                    : " Name one of " + once + " for it"));
      }
      start = once.get(0);
    }
    return minted(flow, id, context, time, start);
  }

  /** @param strategy the name of the one the workflow starts in, whatever it is */
  public Minted mint(String id, Object context, Duration time, String strategy) {
    return minted(known(id), id, context, time, strategy);
  }

  private Workflows.Definition<?> known(String id) {
    Workflows.Definition<?> flow = workflows.flow(id);
    if (flow == null) {
      throw new IllegalArgumentException("There is no workflow \"" + id + "\"");
    }
    return flow;
  }

  private <C> Minted minted(
      Workflows.Definition<C> flow, String id, Object given, Duration time, String start) {
    StepRun<C> run = new StepRun<>(workflows, flow, first(flow, given), null);
    run.strategy = start;
    Engine.Outcome outcome = go(run, List.of());
    if (outcome.pause() == null) {
      return new Minted(null, 0);
    }
    Pause pause = outcome.pause();
    StateStrategy strategy = strategy(run.strategy);
    long limit = time == null ? 0 : System.currentTimeMillis() + time.toMillis();
    long own = pause.expiresAt(run);
    long asked = limit == 0 ? own : own == 0 ? limit : Math.min(limit, own);
    long over = strategy.over(asked);
    Map<String, Object> meta = meta(requested(id), pause.outlet(), run);
    if (over > 0) {
      meta.put(MINTED, over);
    }
    Object context = workflows.mapper.write(run.context());
    StoredState state = new StoredState(flow.id(), context, outcome.indexes(), meta);
    String raw = strategy.keep(state, over == 0 ? -1 : over, null);
    return new Minted(run.strategy + "." + raw, over);
  }

  // ── Settings ──────────────────────────────────────────────────────────────

  /** What a trigger does, and for which workflows. */
  public static final class Builder {
    private static final String DEFAULT = "default";

    private final Workflows workflows;
    private final Map<String, StateStrategy> strategies = new LinkedHashMap<>();
    private Function<String, String> strategyOf;
    private final Map<String, Outlet> outlets = new LinkedHashMap<>();
    private Set<String> allowed;
    private final Set<String> startOnly = new HashSet<>();
    private final Set<String> resumeOnly = new HashSet<>();
    private final Set<String> blocked = new HashSet<>();
    private List<TokenPlace> places =
        List.of(TokenPlace.BODY, TokenPlace.QUERY, TokenPlace.COOKIE);
    private boolean cookies;
    private boolean secureCookies;
    private String tokenName = "wfs";
    private String idName = "wfid";
    private BiFunction<String, Map<String, Object>, Object> contexts = (flow, body) -> null;
    private Predicate<Throwable> restores;
    private int maxRestores = 3;
    private BiConsumer<StoredState, String> beforeResume;
    private BiConsumer<StoredState, Pause> beforeKeep;
    private BiFunction<Object, About, Object> answers = (answer, about) -> answer;
    private UnaryOperator<Supplier<Object>> around = UnaryOperator.identity();
    private Supplier<WorkflowTexts> texts = () -> WorkflowTexts.PLAIN;

    private Builder(Workflows workflows) {
      this.workflows = workflows;
      outlet(Outlet.HTTP);
    }

    private Set<String> known(Set<String> ids) {
      Set<String> out = new HashSet<>();
      for (String id : ids) {
        Workflows.Definition<?> flow = workflows.flow(id);
        if (flow == null) {
          throw new IllegalArgumentException("There is no workflow \"" + id + "\"");
        }
        out.add(flow.id());
      }
      return Set.copyOf(out);
    }

    /** The workflows clients may start and go on with; all of them if this is never said. */
    public Builder allow(String... ids) {
      allowed = allowed == null ? new HashSet<>() : allowed;
      allowed.addAll(List.of(ids));
      return this;
    }

    /** Workflows clients may start here, but not go on with. */
    public Builder startOnly(String... ids) {
      startOnly.addAll(List.of(ids));
      return this;
    }

    /** Workflows clients may go on with here, but not start: the app starts them. */
    public Builder resumeOnly(String... ids) {
      resumeOnly.addAll(List.of(ids));
      return this;
    }

    /** Workflows clients may neither start nor go on with, whatever else is said. */
    public Builder block(String... ids) {
      blocked.addAll(List.of(ids));
      return this;
    }

    /** What keeps the states of workflows that wait. */
    public Builder states(StateStrategy strategy) {
      return states(DEFAULT, strategy);
    }

    /**
     * One of several. The first one is what workflows start with, unless {@link #startIn} says
     * otherwise; {@link StepRun#keepIn} goes over to another.
     *
     * @param name letters, digits, {@code _} and {@code -}: tokens begin with it
     */
    public Builder states(String name, StateStrategy strategy) {
      if (!name.matches("[A-Za-z0-9_-]+")) {
        throw new IllegalArgumentException("\"" + name + "\" cannot be the name of a strategy");
      }
      if (strategies.isEmpty() && strategyOf == null) {
        strategyOf = flow -> name;
      }
      strategies.put(name, strategy);
      return this;
    }

    /** The name of the strategy a workflow starts with, by its id. */
    public Builder startIn(Function<String, String> strategyOf) {
      this.strategyOf = strategyOf;
      return this;
    }

    /** A way to tell others than the client. */
    public Builder outlet(Outlet outlet) {
      outlets.put(outlet.name(), outlet);
      return this;
    }

    /** Where requests may have their token, and in which order it is looked for. */
    public Builder tokenIn(TokenPlace... places) {
      this.places = List.of(places);
      return this;
    }

    /**
     * Has the browser keep the token in a cookie, instead of the client. A cookie has about 4 KB at most:
     * use {@link HeldStates} with it.
     */
    public Builder tokenCookie(boolean secure) {
      cookies = true;
      secureCookies = secure;
      return this;
    }

    /** What the token and the id of the workflow are called: {@code wfs} and {@code wfid}. */
    public Builder names(String token, String id) {
      tokenName = token;
      idName = id;
      return this;
    }

    /** What a workflow knows at first, by its id and the body of the request; null for nothing. */
    public Builder context(BiFunction<String, Map<String, Object>, Object> contexts) {
      this.contexts = contexts;
      return this;
    }

    /**
     * Has a token be good again when a step fails, so that the client can try once more. Steps must bear
     * to be done twice.
     *
     * @param which the failures this is for
     * @param times how often in a row
     */
    public Builder restoreAfter(Predicate<Throwable> which, int times) {
      restores = which;
      maxRestores = times;
      return this;
    }

    /** Asked before a token is used up, with the name of its strategy. May refuse by throwing. */
    public Builder beforeResume(BiConsumer<StoredState, String> check) {
      beforeResume = check;
      return this;
    }

    /** Asked before a state is kept. May note things in its meta, or refuse by throwing. */
    public Builder beforeKeep(BiConsumer<StoredState, Pause> check) {
      beforeKeep = check;
      return this;
    }

    /** Changes answers. */
    public Builder answers(BiFunction<Object, About, Object> answers) {
      this.answers = answers;
      return this;
    }

    /**
     * Runs every request inside something, as a measurement. Not a transaction: when a step fails, a used
     * token would be good again, and what was counted would be forgotten.
     */
    public Builder around(UnaryOperator<Supplier<Object>> around) {
      this.around = around;
      return this;
    }

    /** What clients are told in their language; asked for each request. */
    public Builder texts(Supplier<WorkflowTexts> texts) {
      this.texts = texts;
      return this;
    }

    /** @throws IllegalArgumentException for a workflow there is not, or no strategy */
    public WorkflowTrigger build() {
      if (strategies.isEmpty()) {
        throw new IllegalArgumentException("Nothing keeps the states of workflows that wait");
      }
      return new WorkflowTrigger(this);
    }
  }
}
