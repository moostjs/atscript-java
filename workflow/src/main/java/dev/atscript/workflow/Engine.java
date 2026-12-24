package dev.atscript.workflow;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

/** Goes through the steps of a workflow until one waits, or there are no more. */
final class Engine<C> {
  /**
   * What became of a run.
   *
   * @param pause null when it is over
   * @param indexes where it waits: the place of the step in the list, and in each list inside it. A
   *     place whose condition was being asked is {@code ~i}
   */
  record Outcome(Pause pause, List<Integer> indexes) {}

  private final StepRun<C> run;
  private final List<Integer> indexes;
  private Pause pause;
  private boolean broken;

  private Engine(StepRun<C> run, List<Integer> indexes) {
    this.run = run;
    this.indexes = new ArrayList<>(indexes);
  }

  static <C> Outcome go(StepRun<C> run, List<Integer> indexes) throws Exception {
    Engine<C> engine = new Engine<>(run, indexes);
    engine.through(run.flow.flow().items, 0);
    return new Outcome(engine.pause, engine.indexes);
  }

  private boolean is(Predicate<? super C> condition) {
    return condition.test(run.context);
  }

  private void through(List<Flow.Item<C>> items, int level) throws Exception {
    int saved = indexes.size() > level ? indexes.get(level) : 0;
    int start = saved < 0 ? ~saved : saved;
    boolean waited = indexes.size() > level && saved >= 0;
    boolean asking = false;
    at(level, start);
    try {
      for (int i = start; i < items.size(); i++) {
        if (i > start) {
          cut(level + 1);
        }
        at(level, i);
        Flow.Item<C> item = items.get(i);
        if (item.continues() != null && is(item.continues())) {
          broken = false;
          break;
        }
        if (item.breaks() != null && is(item.breaks())) {
          broken = true;
          break;
        }
        if (!waited && item.condition() != null) {
          asking = true;
          boolean passed = is(item.condition());
          asking = false;
          if (!passed) {
            continue;
          }
        }
        waited = false;
        if (item.step() != null) {
          run.step = run.flow.step(item.step());
          run.waits = null;
          pause = run.flow.handler(item.step()).run(run);
          run.input = null;
          if (pause != null) {
            return;
          }
        } else if (item.steps() != null) {
          rounds(item, level);
          if (pause != null) {
            return;
          }
        }
      }
    } catch (Pause thrown) {
      if (asking) {
        at(level, ~indexes.get(level));
      }
      pause = thrown;
      return;
    }
    cut(level);
  }

  private void rounds(Flow.Item<C> item, int level) throws Exception {
    boolean back = indexes.size() > level + 1;
    for (int round = 1; ; round++) {
      if (item.loop() != null && !back && !is(item.loop())) {
        break;
      }
      back = false;
      if (item.loop() != null && round > item.maxRounds()) {
        throw new IllegalStateException(
            "The loop at "
                + indexes.subList(0, level + 1)
                + " of \""
                + run.flow.id()
                + "\" ran "
                + item.maxRounds()
                + " rounds without a pause. Allow it more if it needs them");
      }
      through(item.steps(), level + 1);
      if (item.loop() == null || broken || pause != null) {
        break;
      }
    }
    broken = false;
  }

  private void at(int level, int index) {
    if (indexes.size() > level) {
      indexes.set(level, index);
    } else {
      indexes.add(index);
    }
  }

  private void cut(int size) {
    while (indexes.size() > size) {
      indexes.remove(indexes.size() - 1);
    }
  }
}
