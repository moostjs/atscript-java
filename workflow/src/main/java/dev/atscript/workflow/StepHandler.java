package dev.atscript.workflow;

/** What a step does. */
@FunctionalInterface
public interface StepHandler<C> {
  /**
   * Returns null to go on with the next step, or a {@link Pause} to wait: then the next request comes
   * to this step again. A pause may be thrown as well; one that is returned lets a transaction around
   * the step be stored.
   */
  Pause run(StepRun<C> step) throws Exception;
}
