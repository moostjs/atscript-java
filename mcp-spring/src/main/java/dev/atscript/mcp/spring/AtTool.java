package dev.atscript.mcp.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Offers a method of a Spring bean to AI assistants as a tool. Its input is an Atscript model, which is
 * checked before the method runs:
 *
 * <pre>{@code
 * @AtTool(value = "find_animals", readOnly = true)
 * AnimalList find(FindAnimals input) {
 *   return animals.find(input.name());
 * }
 * }</pre>
 *
 * <p>The assistant sees the {@code @meta.label} and the {@code @meta.description} of the model and of its
 * fields. A method without a parameter is a tool without input. The hints at the end tell an assistant
 * how careful to be; they protect nothing.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtTool {
  /** The name of the tool, {@code find_animals}: by default, that of the method. */
  String value() default "";

  /** The name for people: by default, the {@code @meta.label} of the input. */
  String title() default "";

  /** What the tool does and when to use it: by default, the {@code @meta.description} of the input. */
  String description() default "";

  /** It changes nothing. */
  boolean readOnly() default false;

  /** It may delete or overwrite something. */
  boolean destructive() default true;

  /** A second call with the same input changes nothing more. */
  boolean idempotent() default false;

  /** It reaches the world outside of the app, for example the web. */
  boolean openWorld() default true;
}
