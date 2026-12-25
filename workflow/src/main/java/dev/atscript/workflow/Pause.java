package dev.atscript.workflow;

import dev.atscript.AtNode;
import dev.atscript.ValidationError;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Has a workflow wait for its next request. A step returns or throws it:
 *
 * <pre>{@code
 * return step.ask(LoginForm.class).error("password", "Wrong name or password");
 * }</pre>
 *
 * <p>Thrown, it takes back what a {@code @Transactional} step has written, as a count of attempts;
 * returned, that is stored.
 */
public final class Pause extends RuntimeException {
  private static final long serialVersionUID = 1;

  static final String HTTP = "http";
  static final String FORM_ERROR = "__form";

  private final String outlet;
  private final transient Object payload;
  private final String target;
  private final String template;
  private final transient Map<String, Object> context;

  /** The form that is asked for, or null. */
  final transient AtNode form;

  private transient List<ValidationError> invalid;
  private transient Map<String, String> errors;
  private transient String message;
  private transient Map<String, Object> params = Map.of();
  private long expiresAt;
  private long latest;
  private String strategy;
  private boolean renewed;

  private Pause(
      String outlet,
      AtNode form,
      Object payload,
      String target,
      String template,
      Map<String, Object> context) {
    // (an answer, not a fault: no stack trace)
    super("Input required", null, false, false);
    this.outlet = outlet;
    this.form = form;
    this.payload = payload;
    this.target = target;
    this.template = template;
    this.context = context;
  }

  /** Asks the client to fill in a form, or to correct it. */
  static Pause form(AtNode form) {
    return new Pause(HTTP, form, null, null, null, Map.of());
  }

  static Pause invalid(AtNode form, List<ValidationError> errors) {
    Pause out = form(form);
    out.invalid = errors;
    return out;
  }

  static Pause refused(AtNode form, String template, Object action) {
    Pause out = form(form);
    out.message = template;
    out.params = new LinkedHashMap<>();
    out.params.put("action", action);
    return out;
  }

  /**
   * Waits for something else than a form: the {@link Outlet} of this name tells whom it concerns.
   *
   * @param payload what is told, or null
   * @param target to whom, or null
   * @param template the name of the text, or null
   * @param context values for the text
   */
  public static Pause outlet(
      String outlet, Object payload, String target, String template, Map<String, Object> context) {
    return new Pause(outlet, null, payload, target, template, context);
  }

  /** Waits until someone opens the link in a message: {@link Outlet#email} sends it. */
  public static Pause email(String target, String template, Map<String, Object> context) {
    return outlet(Outlet.EMAIL, null, target, template, context);
  }

  /** What is wrong with a field, by its path. Only for a form. */
  public Pause error(String path, String message) {
    if (form == null) {
      throw new IllegalStateException("Only a form has errors");
    }
    errors = errors == null ? new LinkedHashMap<>() : errors;
    errors.put(path, message);
    return this;
  }

  /** What is wrong with the form as a whole. */
  public Pause error(String message) {
    if (form == null) {
      throw new IllegalStateException("Only a form has errors");
    }
    this.message = message;
    return this;
  }

  /** How long the workflow waits, instead of the time its states are kept by default. */
  public Pause expiresIn(Duration time) {
    if (time.isNegative() || time.isZero()) {
      throw new IllegalArgumentException("The time must be positive");
    }
    expiresAt = System.currentTimeMillis() + time.toMillis();
    return this;
  }

  public String outlet() {
    return outlet;
  }

  public Object payload() {
    return payload;
  }

  public String target() {
    return target;
  }

  public String template() {
    return template;
  }

  public Map<String, Object> context() {
    return context;
  }

  /** When the workflow stops waiting, in milliseconds; 0 for the default. */
  public long expiresAt() {
    return expiresAt;
  }

  long expiresAt(StepRun<?> run) {
    return expiresAt == 0 && run.waits != null
        ? System.currentTimeMillis() + run.waits.toMillis()
        : expiresAt;
  }

  /** The time to keep the state for, as {@link StateStrategy#keep} takes it. */
  long expiresAt(StateStrategy strategy) {
    long over = latest == 0 ? 0 : strategy.over(expiresAt);
    return latest != 0 && (over == 0 || over > latest) ? latest : expiresAt;
  }

  /** The name of the {@link StateStrategy} the state is kept with. */
  public String strategy() {
    return strategy;
  }

  boolean renewed() {
    return renewed;
  }

  /**
   * What this becomes for one run: a form with its type and what its client may know. (The same pause
   * may be returned twice.)
   *
   * @param known the context as plain values
   */
  Pause of(StepRun<?> run, Object known, WorkflowTexts texts) {
    FormTypes types = run.workflows.forms;
    Pause out;
    if (form == null) {
      out = new Pause(outlet, null, payload, target, template, context);
    } else {
      Map<String, Object> told = types.told(form, known, run.context() instanceof Map);
      Map<String, String> wrong = errors(texts);
      if (wrong != null) {
        told.put("errors", wrong);
      }
      out = new Pause(HTTP, form, texts.form(form, types.of(form)), null, null, told);
    }
    out.expiresAt = expiresAt(run);
    out.latest = run.latest;
    out.strategy = run.strategy;
    out.renewed = run.renewed;
    return out;
  }

  private Map<String, String> errors(WorkflowTexts texts) {
    Map<String, String> out = new LinkedHashMap<>();
    if (invalid != null) {
      for (ValidationError error : invalid) {
        out.putIfAbsent(error.path().isEmpty() ? FORM_ERROR : error.path(), texts.text(error));
      }
      return out;
    }
    if (errors == null && message == null) {
      return null;
    }
    if (errors != null) {
      errors.forEach((path, text) -> out.put(path, texts.text(text)));
    }
    if (message != null) {
      out.put(FORM_ERROR, texts.text(message, params));
    }
    return out;
  }
}
