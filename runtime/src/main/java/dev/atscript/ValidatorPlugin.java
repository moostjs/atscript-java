package dev.atscript;

import java.util.List;
import java.util.Map;

/** Decides a value before the validator does. Must be safe to use from several threads. */
@FunctionalInterface
public interface ValidatorPlugin {
  /** {@code true} accepts the value, {@code false} rejects it, {@code null} leaves it. */
  Boolean check(Context context, AtNode type, Object value);

  /** The validation a plugin is called in. */
  interface Context {
    ValidatorOptions options();

    /** The dotted path of the value. */
    String path();

    /** The type the validation started from. */
    AtNode root();

    /** What the caller passed to {@link Validator#validate(Object, Object)}. */
    Object context();

    /** Validates a value at the current path; its errors are reported here. */
    boolean validate(AtNode type, Object value);

    /** {@link #validate} for a value inside the current one, whose type may let it be missing. */
    boolean validateAt(String name, AtNode type, Object value);

    /** Reports an error with the app's own text at the current path. */
    void error(String message);

    /** Reports an error; a null path is the current one, a null code {@code CUSTOM}. */
    void error(
        String message,
        String path,
        String code,
        Map<String, Object> params,
        List<ValidationError> details);
  }
}
