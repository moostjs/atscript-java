package dev.atscript.workflow;

import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.Normalizer;
import dev.atscript.ValidationError;
import dev.atscript.ValidatorOptions;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/** A step at work: what the workflow knows, what the client sent, and what comes of it. */
public final class StepRun<C> {
  private static final ValidatorOptions WHOLE =
      ValidatorOptions.DEFAULT.unknownProps(ValidatorOptions.UnknownProps.STRIP);
  private static final ValidatorOptions PART =
      WHOLE.partial(ValidatorOptions.Partial.DEEP).plugins(new Draft());

  final Workflows.Definition<C> flow;
  final Workflows workflows;
  C context;

  /** What the client sent, until a step has had it. */
  Object input;

  boolean resumed;
  String step = "";
  String strategy;
  boolean renewed;
  Finish finish;
  Duration waits;

  /** When the workflow is over at the latest, in milliseconds; 0 for never. */
  long latest;

  StepRun(Workflows workflows, Workflows.Definition<C> flow, C context, Object input) {
    this.workflows = workflows;
    this.flow = flow;
    this.context = context;
    this.input = input;
  }

  /** What the workflow knows. Changes are there for the steps that follow. */
  public C context() {
    return context;
  }

  /** Puts another object in the place of the {@link #context}, for one that cannot be changed. */
  public void context(C context) {
    this.context = context;
  }

  /** The id of the workflow. */
  public String flow() {
    return flow.id();
  }

  /** The name of the step. */
  public String step() {
    return step;
  }

  /** Whether the workflow has waited before this request. */
  public boolean resumed() {
    return resumed;
  }

  /** What the client sent, as it came; null for nothing. Steps after the first one get nothing. */
  public Object input() {
    return input;
  }

  // ── Forms ─────────────────────────────────────────────────────────────────

  /**
   * The form the client sent. Fields the form does not have are left out.
   *
   * @param form a generated class
   * @throws Pause when it did not send one, or one with errors: the client is asked for it
   */
  public <T> T input(Class<T> form) {
    return input(type(form));
  }

  /** As {@link #input(Class)}, for a form that has no class of its own. */
  public <T> T input(AtType<T> type) {
    return type.bind(values(type.node(), WHOLE));
  }

  /**
   * What the client did with a form that offers actions as well.
   *
   * @throws Pause as for {@link #input(Class)}, and for an action the form does not have
   */
  public <T> FormInput<T> read(Class<T> form) {
    return read(type(form));
  }

  /** As {@link #read(Class)}, for a form that has no class of its own. */
  public <T> FormInput<T> read(AtType<T> type) {
    AtNode node = type.node();
    String action = action(node);
    if (action == null) {
      return new FormInput<>(type, null, values(node, WHOLE));
    }
    boolean data = has("formData");
    if (workflows.forms.actions(node).plain().contains(action)) {
      if (data) {
        throw Pause.refused(
            node, "Action \"{action}\" requires no data; input not allowed here", action);
      }
      return new FormInput<>(type, action, null);
    }
    if (!data) {
      throw Pause.refused(node, "Action \"{action}\" expects input", action);
    }
    return new FormInput<>(type, action, values(node, PART));
  }

  /**
   * The form the client sent, for a step that knows no actions: any action is refused, with a reason the
   * user reads in the form.
   *
   * @throws Pause as for {@link #input(Class)}, and for any action
   * @throws IllegalStateException for a form with actions that bring data: those need a {@link
   *     FormInput}
   */
  public <T> T only(Class<T> form) {
    return only(type(form));
  }

  /** Whether a form has actions that bring what is filled in so far: {@code @wf.action.withData}. */
  public static boolean takesData(Class<?> form) {
    return !new FormTypes().actions(type(form).node()).withData().isEmpty();
  }

  <T> T only(AtType<T> type) {
    AtNode node = type.node();
    if (!workflows.forms.actions(node).withData().isEmpty()) {
      throw new IllegalStateException(
          type.javaType().getSimpleName() + " has actions with data: take a FormInput of it");
    }
    String action = action(node);
    if (action != null) {
      throw Pause.refused(
          node,
          has("formData")
              ? "Action \"{action}\" requires no data; input not allowed here"
              : "Action \"{action}\" requires no data but this step expects input",
          action);
    }
    return input(type);
  }

  /**
   * The action the client sent, or null. For a step that does not mind what else is in the form: a {@link
   * FormInput} is refused when a field that is there is wrong, as one that is still empty.
   *
   * @throws Pause for an action the form does not have
   */
  public String action(AtType<?> type) {
    return action(type.node());
  }

  /**
   * Asks for a form (again): to be returned or thrown, perhaps with what is {@link
   * Pause#error(String, String) wrong}.
   */
  public Pause ask(Class<?> form) {
    return ask(type(form));
  }

  /** As {@link #ask(Class)}, for a form that has no class of its own. */
  public Pause ask(AtType<?> type) {
    return Pause.form(type.node());
  }

  static <T> AtType<T> type(Class<T> form) {
    AtType<T> type = AtType.of(form);
    if (type == null) {
      throw new IllegalArgumentException(form.getName() + " is no class generated from a model");
    }
    return type;
  }

  private boolean has(String name) {
    return input instanceof Map<?, ?> envelope && envelope.containsKey(name);
  }

  private Object sent(String name) {
    return ((Map<?, ?>) input).get(name);
  }

  private String action(AtNode form) {
    if (!has("action")) {
      return null;
    }
    Object action = sent("action");
    FormTypes.Actions offered = workflows.forms.actions(form);
    if (action instanceof String name
        && (offered.plain().contains(name) || offered.withData().contains(name))) {
      return name;
    }
    throw Pause.refused(
        form,
        FormTypes.declares(form, action)
            ? "Action \"{action}\" is not supported in a row of a list or in a variant of a union"
            : "Action \"{action}\" is not supported",
        action);
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> values(AtNode form, ValidatorOptions options) {
    if (!has("formData")) {
      throw Pause.form(form);
    }
    Object value = Normalizer.normalize(form, sent("formData"), options);
    List<ValidationError> errors = form.validator(options).validate(value);
    if (!errors.isEmpty()) {
      throw Pause.invalid(form, errors);
    }
    // (who reads it again gets what was checked)
    ((Map<String, Object>) input).put("formData", value);
    return (Map<String, Object>) value;
  }

  // ── What comes of it ──────────────────────────────────────────────────────

  /**
   * What the client is told when the workflow is over. The steps that follow are still done; the last
   * one that says something is heard.
   */
  public void finish(Finish finish) {
    this.finish = finish;
  }

  /** How long the workflow waits if this step pauses, unless the pause says so itself. */
  public void expiresIn(Duration time) {
    waits = time;
  }

  /**
   * When this workflow stops waiting at the latest, whatever the pause or the step says. It holds for the
   * next pause only: a step that is to end a workflow at some time says so each time it runs.
   */
  public void endsBy(Instant end) {
    latest = end.toEpochMilli();
  }

  /**
   * Keeps the state with another {@link StateStrategy} from here on, as one that stores it once
   * something is at stake.
   */
  public void keepIn(String strategy) {
    this.strategy = strategy;
  }

  /**
   * Has the client get a new token with the next pause, and the one it used is not used again. For a link
   * that was sent: once it was opened, a copy of it is worth nothing. (A sealed token stays good until it
   * is over.)
   */
  public void renewToken() {
    renewed = true;
  }
}
