package dev.atscript.workflow;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The workflows of an app: their steps, and what each step does. Immutable, and may be shared between
 * threads.
 *
 * <pre>{@code
 * Workflows workflows = Workflows.builder()
 *     .flow("greeting", Flow.of(Greeting.class).step("ask").step("greet"))
 *     .step("ask", Greeting.class, step -> { step.context().name = step.input(NameForm.class).name(); return null; })
 *     .step("greet", Greeting.class, step -> { step.finish(Finish.with("Hello " + step.context().name)); return null; })
 *     .build();
 * }</pre>
 *
 * A {@link WorkflowTrigger} runs them for clients.
 */
public final class Workflows {
  /** A workflow and the names its steps have among all. */
  record Definition<C>(String id, String prefix, Flow<C> flow, Map<String, Step<?>> steps) {
    String step(String name) {
      return named(prefix, name);
    }

    /** The step at a place, or null where there is none; also for a place that is not a step's. */
    String stepAt(List<Integer> indexes) {
      List<Flow.Item<C>> items = flow.items;
      String out = null;
      for (int index : indexes) {
        int at = index < 0 ? ~index : index;
        if (items == null || at >= items.size()) {
          return null;
        }
        Flow.Item<C> item = items.get(at);
        items = item.steps();
        out = item.step() == null ? null : step(item.step());
      }
      return out;
    }

    @SuppressWarnings("unchecked")
    StepHandler<C> handler(String name) {
      return (StepHandler<C>) steps.get(step(name)).handler();
    }
  }

  record Step<C>(Class<C> context, StepHandler<C> handler) {}

  private final Map<String, Definition<?>> flows;
  final ContextMapper mapper;
  final FormTypes forms = new FormTypes();

  private Workflows(Map<String, Definition<?>> flows, ContextMapper mapper) {
    this.flows = flows;
    this.mapper = mapper;
  }

  public static Builder builder() {
    return new Builder();
  }

  Definition<?> flow(String id) {
    return flows.get(plain(id));
  }

  /** The id of a workflow: a client may write it with a slash before it. */
  static String plain(String id) {
    int from = 0;
    while (from < id.length() && id.charAt(from) == '/') {
      from++;
    }
    return id.substring(from);
  }

  /** The full name of a step that a workflow of a group names. */
  private static String named(String prefix, String name) {
    return plain(prefix.isEmpty() || name.startsWith("/") ? name : prefix + "/" + name);
  }

  /** Collects workflows and steps. */
  public static final class Builder {
    private final Map<String, Definition<?>> flows = new LinkedHashMap<>();
    private final Map<String, Step<?>> steps = new HashMap<>();
    private ContextMapper mapper = ContextMapper.PLAIN;

    private Builder() {}

    public Builder flow(String id, Flow<?> flow) {
      return flow("", id, flow);
    }

    /**
     * A workflow of a group: its id and the names of its steps are inside {@code prefix}.
     */
    public <C> Builder flow(String prefix, String id, Flow<C> flow) {
      String full = named(prefix, id);
      if (full.isEmpty() || full.chars().anyMatch(c -> ":*?%".indexOf(c) >= 0)) {
        throw new IllegalArgumentException("\"" + full + "\" cannot be the id of a workflow");
      }
      if (flows.put(full, new Definition<>(full, plain(prefix), flow, steps)) != null) {
        throw new IllegalArgumentException("There are two workflows \"" + full + "\"");
      }
      return this;
    }

    /**
     * What a step does.
     *
     * @param context the class of the contexts it works with, or one they all extend
     */
    public <C> Builder step(String name, Class<C> context, StepHandler<C> handler) {
      if (steps.put(plain(name), new Step<>(context, handler)) != null) {
        throw new IllegalArgumentException("There are two steps \"" + plain(name) + "\"");
      }
      return this;
    }

    public Builder contexts(ContextMapper mapper) {
      this.mapper = mapper;
      return this;
    }

    /** @throws IllegalArgumentException when a workflow has a step nobody does */
    public Workflows build() {
      flows.values().forEach(flow -> check(flow, flow.flow().items));
      return new Workflows(Map.copyOf(flows), mapper);
    }

    private <C> void check(Definition<C> flow, List<? extends Flow.Item<?>> items) {
      if (items.isEmpty()) {
        throw new IllegalArgumentException("The workflow \"" + flow.id() + "\" has no steps");
      }
      for (Flow.Item<?> item : items) {
        if (item.steps() != null) {
          check(flow, item.steps());
        } else if (item.step() != null) {
          Step<?> step = steps.get(flow.step(item.step()));
          if (step == null) {
            throw new IllegalArgumentException(
                "Nothing does the step \"" + flow.step(item.step()) + "\" of \"" + flow.id() + "\"");
          }
          if (!step.context().isAssignableFrom(flow.flow().context)) {
            throw new IllegalArgumentException(
                "The step \""
                    + flow.step(item.step())
                    + "\" works with "
                    + step.context().getName()
                    + ", and \""
                    + flow.id()
                    + "\" has a "
                    + flow.flow().context.getName());
          }
        }
      }
    }
  }
}
