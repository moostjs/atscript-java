package dev.atscript.workflow.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A step of {@link AtWorkflows}. The method may take
 *
 * <ul>
 *   <li>the context of the workflow, by its class or one it extends;
 *   <li>what the client sent, with {@link StepInput @StepInput};
 *   <li>the {@link dev.atscript.workflow.StepRun}, for everything else.
 * </ul>
 *
 * It returns nothing, or a {@link dev.atscript.workflow.Pause} to wait. With {@code @Transactional}, what a
 * step has written is stored when it returns, a pause as well, and taken back when it throws; for checked
 * exceptions only with {@code rollbackFor}.
 *
 * <p>What the client sent is looked at before the method is called, and so before a {@code
 * @PreAuthorize} on it.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtStep {
  String value();

  /** How long the workflow waits if this step pauses, as {@code 15m} or {@code 7d}. */
  String expiresIn() default "";
}
