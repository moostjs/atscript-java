package dev.atscript.workflow.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * A workflow of {@link AtWorkflows}: the method takes nothing and returns its {@link
 * dev.atscript.workflow.Flow}. It is called once, when the app starts.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtFlow {
  /** The id clients start it by. */
  String value();
}
