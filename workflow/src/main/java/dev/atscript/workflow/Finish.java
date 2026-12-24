package dev.atscript.workflow;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * What a client is told when a workflow is over: data, a message, and where to go.
 *
 * <pre>{@code
 * step.finish(Finish.with(order).message(Finish.Level.SUCCESS, "Thank you").go(Go.to("/orders")));
 * }</pre>
 */
public final class Finish {
  /** How a message is shown. */
  public enum Level {
    INFO,
    SUCCESS,
    WARN,
    ERROR
  }

  /** One of the ways a client can choose from. */
  public record Choice(String label, Go go) {}

  private final String aborted;
  private final Object data;
  private Map<String, Object> message;
  private Map<String, Object> next;
  private final List<WorkflowCookie> cookies = new ArrayList<>();

  private Finish(String aborted, Object data) {
    this.aborted = aborted;
    this.data = data;
  }

  public static Finish done() {
    return new Finish(null, null);
  }

  /** @param data anything that can be written as JSON. All of it goes to the client */
  public static Finish with(Object data) {
    return new Finish(null, data);
  }

  /** The workflow did not come to its end, as when the user gave up. {@code reason} is for programs. */
  public static Finish aborted(String reason) {
    return new Finish(reason, null);
  }

  public Finish message(Level level, String text) {
    message = new LinkedHashMap<>();
    message.put("level", level.name().toLowerCase(Locale.ROOT));
    message.put("text", text);
    return this;
  }

  /** The client goes on at once. */
  public Finish go(Go go) {
    next("immediate").put("action", go.value());
    return this;
  }

  /** The client goes on after a while, with a countdown. */
  public Finish goAfter(Duration time, Go go) {
    next("auto").put("timeoutMs", time.toMillis());
    next.put("action", go.value());
    return this;
  }

  /** {@link #goAfter} with a button that ends the wait. */
  public Finish goAfter(Duration time, Go go, String button) {
    goAfter(time, go).next.put("skipButton", label(button));
    return this;
  }

  /** {@link #goAfter} with a button to stay. */
  public Finish goAfterUnless(Duration time, Go go, String button) {
    Map<String, Object> skip = label(button);
    skip.put("behavior", "cancel");
    goAfter(time, go).next.put("skipButton", skip);
    return this;
  }

  /** The user chooses where to go. */
  public Finish choose(Choice... choices) {
    return choose(null, choices);
  }

  /** @param first the one that stands out, or null */
  public Finish choose(Choice first, Choice... others) {
    next("manual");
    if (first != null) {
      next.put("primary", button(first));
    }
    if (others.length > 0) {
      List<Object> options = new ArrayList<>();
      for (Choice other : others) {
        options.add(button(other));
      }
      next.put("options", options);
    }
    return this;
  }

  /** A cookie the browser gets along with the answer, as that of a session. */
  public Finish cookie(WorkflowCookie cookie) {
    cookies.add(cookie);
    return this;
  }

  List<WorkflowCookie> cookies() {
    return cookies;
  }

  private Map<String, Object> next(String trigger) {
    next = new LinkedHashMap<>();
    next.put("trigger", trigger);
    return next;
  }

  private static Map<String, Object> label(String text) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("label", text);
    return out;
  }

  private static Map<String, Object> button(Choice choice) {
    Map<String, Object> out = label(choice.label());
    out.put("action", choice.go().value());
    return out;
  }

  /** The envelope of {@code @atscript/moost-wf}. */
  Map<String, Object> value(ContextMapper mapper, WorkflowTexts texts) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("finished", true);
    if (aborted != null) {
      out.put("aborted", true);
      out.put("reason", aborted);
    }
    if (data != null) {
      out.put("data", mapper.tell(data));
    }
    if (message != null) {
      out.put("message", translated(message, "text", texts));
    }
    if (next != null) {
      Map<String, Object> told = new LinkedHashMap<>(next);
      told.replaceAll(
          (key, value) ->
              switch (key) {
                case "skipButton", "primary" -> translated(value, "label", texts);
                case "options" ->
                    ((List<?>) value).stream().map(one -> translated(one, "label", texts)).toList();
                default -> value;
              });
      out.put("next", told);
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> translated(Object value, String name, WorkflowTexts texts) {
    Map<String, Object> out = new LinkedHashMap<>((Map<String, Object>) value);
    out.computeIfPresent(name, (key, text) -> texts.text((String) text));
    return out;
  }
}
