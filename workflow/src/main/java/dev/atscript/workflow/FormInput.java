package dev.atscript.workflow;

import dev.atscript.AtType;
import java.util.Map;

/**
 * What came for a form: all of it, or one of the actions it offers ({@code @ui.form.action},
 * {@code @wf.action.withData}).
 */
public final class FormInput<T> {
  private final AtType<T> type;
  private final String action;
  private final Map<String, Object> values;

  FormInput(AtType<T> type, String action, Map<String, Object> values) {
    this.type = type;
    this.action = action;
    this.values = values;
  }

  /** The name of the action, or null when the form was sent. */
  public String action() {
    return action;
  }

  /**
   * The values as plain JSON. Of an action those that are filled in so far, or null for one that comes
   * alone.
   */
  public Map<String, Object> values() {
    return values;
  }

  /**
   * The form that was sent.
   *
   * @throws IllegalStateException for an action: its values need not be complete
   */
  public T value() {
    if (action != null) {
      throw new IllegalStateException("The action \"" + action + "\" has no complete form");
    }
    return type.bind(values);
  }
}
