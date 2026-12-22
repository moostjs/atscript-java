package dev.atscript.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Tells why a row cannot have some actions now. The method takes an {@link
 * dev.atscript.db.ActionRow} and returns the reason people read: null when the row can have them, an
 * empty text for no reason. It is asked for each row of a list, so it should not read from the
 * database.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtRefusal {
  /** The names of the actions. */
  String[] value();
}
