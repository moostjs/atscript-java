package dev.atscript.workflow.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The form a step needs: a class generated from its model. The step is done only once the client has
 * sent it without errors; until then it is asked for it.
 *
 * <p>A form with actions of its own ({@code @ui.form.action}, {@code @wf.action.withData}) is taken as a
 * {@link dev.atscript.workflow.FormInput} of the class: it tells which one the user chose.
 */
@Documented
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface StepInput {}
