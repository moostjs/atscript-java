package dev.atscript.spring;

import dev.atscript.db.TableAction.Level;
import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * An action of a table that is not run by its controller, but listed by it: one that opens a page
 * ({@link #navigate}), is run by another endpoint ({@link #post}) or, with neither, by the client app
 * itself under its name. An {@link AtRefusal} may refuse it on some rows.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(AtClientAction.All.class)
public @interface AtClientAction {
  /** What programs call it. */
  String value();

  /** What people read. */
  String label();

  Level level();

  /** The page to open; {@code $1} stands for the id of the row. */
  String navigate() default "";

  /** The path from the root of the server a POST runs it at. */
  String post() default "";

  /** The model of a form the client asks for first. */
  Class<?> form() default Void.class;

  String icon() default "";

  /** One of {@code positive}, {@code negative}, {@code warning}, {@code primary}, {@code secondary}. */
  String intent() default "";

  String description() default "";

  /** Its place among the others; 0 for none. */
  int order() default 0;

  /** Whether a click on a row runs it; one at most for each level. */
  boolean byDefault() default false;

  /** As {@link AtAction#prompt}. */
  String[] prompt() default {};

  /** A key that runs it. */
  String shortcut() default "";

  /** The fields its {@link AtRefusal} reads of a row, beside those of its id. */
  String[] fields() default {};

  /** All of a controller. */
  @Documented
  @Target(ElementType.TYPE)
  @Retention(RetentionPolicy.RUNTIME)
  @interface All {
    AtClientAction[] value();
  }
}
