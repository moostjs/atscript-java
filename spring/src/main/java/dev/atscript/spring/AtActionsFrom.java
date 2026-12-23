package dev.atscript.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Repeatable;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Offers the actions of a table on a view that shows its rows:
 *
 * <pre>{@code
 * @RestController
 * @RequestMapping("/api/order-board")
 * @AtActionsFrom(OrderController.class)
 * class OrderBoardController extends AtReadOnlyTableController<OrderBoard> { … }
 * }</pre>
 *
 * <p>They come after the view's own, and only those for rows. The controller of the table decides, as
 * for its own rows: a request is offered what {@link AtReadOnlyTableController#rules()} and {@link
 * AtReadOnlyTableController#actionRules()} of that one allow, and running an action is a request to
 * its endpoint, with all the checks that has. For "all rows that match this query" the view finds the
 * rows and has that endpoint run them, some at a time.
 */
@Documented
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Repeatable(AtActionsFrom.All.class)
public @interface AtActionsFrom {
  /** The controller of the table. */
  Class<? extends AtReadOnlyTableController<?>> value();

  /** The names of the actions to offer; none for all that are for rows. */
  String[] actions() default {};

  /**
   * Which fields of the view tell the row of the table: the fields of a key of the table, each as
   * {@code "id=orderId"}, or {@code "id"} where the view has the same name for it. Needed where the
   * view does not just show the key of the table, or shows it twice.
   */
  String[] ids() default {};

  /** All of a controller. */
  @Documented
  @Target(ElementType.TYPE)
  @Retention(RetentionPolicy.RUNTIME)
  @interface All {
    AtActionsFrom[] value();
  }
}
