package dev.atscript;

import java.util.List;

/** A value does not match its type. */
public final class ValidationException extends RuntimeException {
  private final transient List<ValidationError> errors;

  public ValidationException(List<ValidationError> errors) {
    super(errors.get(0).toString());
    this.errors = errors;
  }

  public List<ValidationError> errors() {
    return errors;
  }
}
