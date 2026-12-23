package dev.atscript.arbac.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The resource roles know a controller by, or one of its methods. A controller of a table or a list
 * that has none is known by the name of its model.
 *
 * <p>Any other controller is governed by roles only if it has this annotation, on the class or on a
 * method: then each method is an action, called as the method or as {@link ArbacAction} says.
 */
@Documented
@Inherited
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
public @interface ArbacResource {
  String value();
}
