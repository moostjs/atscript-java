package dev.atscript.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The steps of a workflow, one after the other, with conditions and loops:
 *
 * <pre>{@code
 * Flow<Order> order = Flow.of(Order.class)
 *     .step("address")
 *     .step("approve", o -> o.total > 1000)
 *     .loop(o -> !o.paid, pay -> pay.step("method").step("charge"))
 *     .step("done");
 * }</pre>
 *
 * <p>What a workflow knows is its context, an object its steps read and change. Between requests it is
 * kept as JSON, so its class is one that can be written and read as that: a class with fields, a
 * generated model, or a {@code Map<String, Object>}.
 *
 * <p>Conditions are asked just before what they are for, and never again for a step that waits.
 */
public final class Flow<C> {
  static final int MAX_ROUNDS = 10_000;

  /** One place in a list of steps: a step, a group of steps, or a way out. */
  record Item<C>(
      String step,
      List<Item<C>> steps,
      Predicate<? super C> condition,
      Predicate<? super C> loop,
      int maxRounds,
      Predicate<? super C> breaks,
      Predicate<? super C> continues) {}

  final Class<C> context;
  final List<Item<C>> items = new ArrayList<>();

  private Flow(Class<C> context) {
    this.context = context;
  }

  public static <C> Flow<C> of(Class<C> context) {
    return new Flow<>(context);
  }

  /**
   * A step, by its name. One of another group of workflows is named from the root: {@code
   * /auth/code}.
   */
  public Flow<C> step(String name) {
    return step(name, null);
  }

  /** A step that is left out where the condition is false. */
  public Flow<C> step(String name, Predicate<? super C> condition) {
    if (name.isEmpty()) {
      throw new IllegalArgumentException("A step needs a name");
    }
    return add(new Item<>(name, null, condition, null, 0, null, null));
  }

  /** Several steps for one condition. */
  public Flow<C> when(Predicate<? super C> condition, Consumer<Flow<C>> steps) {
    return add(new Item<>(null, inner(steps), condition, null, 0, null, null));
  }

  /** Steps that are repeated as long as the condition is true; it is asked before each round. */
  public Flow<C> loop(Predicate<? super C> condition, Consumer<Flow<C>> steps) {
    return loop(condition, MAX_ROUNDS, steps);
  }

  /** @param maxRounds after how many rounds without a pause it is given up, as one that never ends */
  public Flow<C> loop(Predicate<? super C> condition, int maxRounds, Consumer<Flow<C>> steps) {
    return add(new Item<>(null, inner(steps), null, condition, maxRounds, null, null));
  }

  /** Leaves the steps this is among, and the loop that repeats them, where the condition is true. */
  public Flow<C> breakIf(Predicate<? super C> condition) {
    return add(new Item<>(null, null, null, null, 0, condition, null));
  }

  /** Leaves out the rest of the steps this is among; a loop goes on with its next round. */
  public Flow<C> continueIf(Predicate<? super C> condition) {
    return add(new Item<>(null, null, null, null, 0, null, condition));
  }

  private Flow<C> add(Item<C> item) {
    items.add(item);
    return this;
  }

  private List<Item<C>> inner(Consumer<Flow<C>> steps) {
    Flow<C> inner = new Flow<>(context);
    steps.accept(inner);
    return List.copyOf(inner.items);
  }
}
