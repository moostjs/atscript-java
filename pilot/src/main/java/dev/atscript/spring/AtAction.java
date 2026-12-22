package dev.atscript.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Offers a method of an {@link AtReadOnlyTableController} to clients as an action, a button of a
 * table:
 *
 * <pre>{@code
 * @PostMapping("/actions/ship")
 * @AtAction(value = "ship", label = "Ship", fields = "status")
 * void ship(@ActionId long id) {
 *   orders.ship(id);
 * }
 *
 * @AtRefusal("ship")
 * String notYet(ActionRow order) {
 *   return "paid".equals(order.string("status")) ? null : "Not paid yet";
 * }
 * }</pre>
 *
 * <p>Its parameters say what it is about. One row: {@link ActionId @ActionId} or an {@link
 * dev.atscript.db.ActionRow}. Several rows: a list of either, or an {@link
 * dev.atscript.db.ActionTarget} to take them in batches. With none of these it is about the whole
 * table. {@link ActionInput @ActionInput} is what the client asks for in a form, and an {@link
 * dev.atscript.db.ActionRun} is all of the request.
 */
@Documented
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface AtAction {
  /** What programs call it. */
  String value();

  /** What people read. */
  String label();

  String icon() default "";

  /** One of {@code positive}, {@code negative}, {@code warning}, {@code primary}, {@code secondary}. */
  String intent() default "";

  String description() default "";

  /** Its place among the others; 0 for none. */
  int order() default 0;

  /** Whether a click on a row runs it; one at most for each kind. */
  boolean byDefault() default false;

  /**
   * What the client asks before it runs it; {@code $1} stands for the id. A second text is for more
   * than one row, {@code $N} stands for how many.
   */
  String[] prompt() default {};

  /** A key that runs it. */
  String shortcut() default "";

  /** The fields the method and its {@link AtRefusal} read of a row, beside those of its id. */
  String[] fields() default {};

  /** Rows that are refused are left out; without this one of them refuses the whole request. */
  boolean skipRefused() default false;

  /** The most ids a request may name. */
  int maxIds() default 1000;

  /** Whether a client may name "all rows that match this query" instead of ids. */
  boolean queryTarget() default false;

  /** The most rows such a query may name. */
  int maxRows() default 10_000;

  /** How many rows an {@link dev.atscript.db.ActionTarget} gives at a time. */
  int batchSize() default 500;
}
