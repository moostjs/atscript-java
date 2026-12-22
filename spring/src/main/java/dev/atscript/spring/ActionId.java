package dev.atscript.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * The id of the row an {@link AtAction} is about, or a list of them. An id of one field is its value
 * ({@code long}, {@code String}, {@code UUID}); any id can be a {@code Map} of its fields.
 */
@Documented
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface ActionId {}
