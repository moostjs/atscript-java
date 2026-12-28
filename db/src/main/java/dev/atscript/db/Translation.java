package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.Messages;
import dev.atscript.Translator;
import dev.atscript.ValidationError;
import dev.atscript.internal.UserTexts;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.System.Logger;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What an app tells its clients, in one language. To be kept: it remembers the messages. */
public final class Translation {
  private static final Logger LOG = System.getLogger(Translation.class.getName());
  private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\w+)\\}");

  /** The messages of the library, by code. */
  private static final Map<String, String> TEMPLATES = templates();

  private final Translator translator;
  private final String language;
  private final Map<String, String> templates;
  private volatile Map<String, String> messages;

  public Translation(Translator translator, String language) {
    this(translator, language, TEMPLATES);
  }

  private Translation(Translator translator, String language, Map<String, String> templates) {
    this.translator = translator;
    this.language = language;
    this.templates = templates;
  }

  /** This one with more messages: types take their translations along. */
  public Translation and(Map<String, String> templates) {
    Map<String, String> all = new LinkedHashMap<>(this.templates);
    all.putAll(templates);
    return new Translation(translator, language, all);
  }

  public String language() {
    return language;
  }

  private static Map<String, String> templates() {
    Map<String, String> out = new LinkedHashMap<>(Messages.templates());
    try (InputStream in = Translation.class.getResourceAsStream("messages.json")) {
      Values.object(AtJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8)))
          .forEach((code, text) -> out.put(code, (String) text));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return out;
  }

  private String translated(String id, Map<String, Object> params) {
    try {
      return translator.translate(id, params, language);
    } catch (RuntimeException e) {
      // (the client gets the text as it is written)
      LOG.log(Logger.Level.ERROR, "The translator failed for \"" + id + "\"", e);
      return null;
    }
  }

  /** A text of the app, translated where there is a translation. */
  public String text(String text) {
    String out = translated(text, Map.of());
    return out == null ? text : out;
  }

  /** A message of the app with values in it. */
  public String text(String template, Map<String, Object> params) {
    String out = translated(template, params);
    return out == null ? Messages.format(template, params) : out;
  }

  /**
   * A message known by a code.
   *
   * @param template what it is without a translation, with {@code {name}} for values
   */
  public String message(String code, String template, Map<String, Object> params) {
    String out = translated(code, params);
    return out == null ? Messages.format(template, params) : out;
  }

  /** What is wrong with a value. */
  public String text(ValidationError error) {
    boolean known = !error.custom() && error.code() != null && !error.code().isEmpty();
    Map<String, Object> params = error.params() == null ? Map.of() : error.params();
    String out = translated(known ? error.code() : error.message(), params);
    return out == null ? error.message() : out;
  }

  /** The messages of the library that have a translation, with placeholders for their values. */
  private Map<String, String> messages() {
    Map<String, String> out = messages;
    if (out == null) {
      out = new LinkedHashMap<>();
      for (Map.Entry<String, String> message : templates.entrySet()) {
        Map<String, Object> params = new LinkedHashMap<>();
        Matcher names = PLACEHOLDER.matcher(message.getValue());
        while (names.find()) {
          params.put(names.group(1), names.group());
        }
        String text = translated(message.getKey(), params);
        if (text != null && !text.equals(message.getValue())) {
          out.put(message.getKey(), text);
        }
      }
      messages = out;
    }
    return out;
  }

  // ── Types ─────────────────────────────────────────────────────────────────

  /** The answer of {@code /meta}: its type and its actions are translated. */
  public Map<String, Object> meta(Map<String, Object> meta) {
    Map<String, Object> out = new LinkedHashMap<>(meta);
    boolean changed = false;
    if (meta.get("actions") instanceof List<?> actions) {
      out.put("actions", mapped(actions, action -> action(Values.object(action))));
      changed = out.get("actions") != actions;
    }
    out.put("type", type(meta.get("type"), changed));
    return out;
  }

  /** A type clients make a form from. */
  public Object form(Object type) {
    return type(type, false);
  }

  /**
   * The type, with what a client translates itself as {@code $i18n}: the messages of its validator,
   * and the texts in functions.
   */
  private Object type(Object type, boolean marked) {
    Map<String, String> texts = new LinkedHashMap<>();
    Object value = walk(type, null, texts);
    Map<String, Object> own = new LinkedHashMap<>(messages());
    own.putAll(texts);
    if (own.isEmpty() && value == type && !marked) {
      return type;
    }
    Map<String, Object> out = new LinkedHashMap<>(Values.object(value));
    out.put("$i18n", own);
    return out;
  }

  /** {@code mode} says what a value is: as {@link UserTexts#of}, or {@code "metadata"}, or null. */
  private Object walk(Object value, Object mode, Map<String, String> texts) {
    if (value instanceof List<?> list) {
      Object inner = "metadata".equals(mode) ? null : mode;
      return mapped(list, item -> walk(item, inner, texts));
    }
    if (value instanceof String text) {
      if ("expression".equals(mode)) {
        for (String literal : UserTexts.in(text)) {
          String translated = translated(literal, Map.of());
          if (translated != null && !translated.equals(literal)) {
            texts.putIfAbsent(literal, translated);
          }
        }
        return text;
      }
      // (a format has its message from the library: clients know it by its code)
      return Boolean.TRUE.equals(mode) && Messages.formatCode(text) == null ? same(text) : text;
    }
    return value instanceof Map
        ? mapped(Values.object(value), (key, item) -> walk(item, mode(key, mode), texts))
        : value;
  }

  private static Object mode(String key, Object mode) {
    if (mode instanceof List<?> fields) {
      return fields.contains(key + "()") ? "expression" : fields.contains(key) ? true : null;
    }
    Object own = "metadata".equals(mode) ? UserTexts.of(key) : null;
    return own != null ? own : key.equals("metadata") ? key : null;
  }

  /** The text itself, not one like it, when there is no translation. */
  private String same(String text) {
    String out = text(text);
    return out.equals(text) ? text : out;
  }

  private Object action(Map<String, Object> action) {
    return mapped(
        action,
        (key, value) ->
            switch (key) {
              case "label", "description" -> same((String) value);
              case "promptText" ->
                  value instanceof List<?> both
                      ? mapped(both, one -> same((String) one))
                      : same((String) value);
              default -> value;
            });
  }

  // (what does not change is given back as it is, so that it need not be compared)

  private static Object mapped(List<?> list, UnaryOperator<Object> step) {
    List<Object> out = new ArrayList<>(list.size());
    boolean changed = false;
    for (Object item : list) {
      Object mapped = step.apply(item);
      changed |= mapped != item;
      out.add(mapped);
    }
    return changed ? out : list;
  }

  private static Object mapped(
      Map<String, Object> map, BiFunction<String, Object, Object> step) {
    Map<String, Object> out = null;
    for (Map.Entry<String, Object> entry : map.entrySet()) {
      Object mapped = step.apply(entry.getKey(), entry.getValue());
      if (mapped != entry.getValue()) {
        out = out == null ? new LinkedHashMap<>(map) : out;
        out.put(entry.getKey(), mapped);
      }
    }
    return out == null ? map : out;
  }

  // ── Errors ────────────────────────────────────────────────────────────────

  /**
   * The body of an error, {@code {message, code?, params?, errors?}}: each message is known by its code,
   * the app's own by itself. Where the message on top is the one of the first entry, it stays that.
   */
  public Map<String, Object> error(Map<String, Object> body) {
    if (!(body.get("message") instanceof String message)) {
      return body;
    }
    Map<String, Object> out = new LinkedHashMap<>(body);
    boolean told = false;
    if (body.get("errors") instanceof List<?> source) {
      Map<?, ?> first = source.isEmpty() ? null : entry(source.get(0));
      if (first == null) {
        out.put("errors", entries(source));
      } else {
        String text = translated(first);
        Map<String, Object> translated = entry(first, text);
        List<Object> errors = new ArrayList<>(source.size());
        errors.add(translated);
        errors.addAll(entries(source.subList(1, source.size())));
        out.put("errors", errors);
        boolean withPath = message.equals(top(first));
        if (withPath || message.equals(first.get("message"))) {
          message = withPath ? top(translated) : (String) translated.get("message");
          told = text != null || own(first);
        }
      }
    }
    if (!told) {
      String id = body.get("code") instanceof String code && !code.isEmpty() ? code : (String) body.get("message");
      String text = translated(id, params(body));
      message = text == null ? message : text;
    }
    out.put("message", message);
    return out;
  }

  /** What is an entry of {@code errors}, or null. */
  private static Map<?, ?> entry(Object error) {
    return error instanceof Map<?, ?> raw && raw.get("message") instanceof String ? raw : null;
  }

  private static boolean own(Map<?, ?> entry) {
    return Boolean.TRUE.equals(entry.get("custom"));
  }

  private static Map<String, Object> params(Map<?, ?> from) {
    return from.get("params") == null ? Map.of() : Values.object(from.get("params"));
  }

  private String translated(Map<?, ?> entry) {
    String id =
        !own(entry) && entry.get("code") instanceof String code && !code.isEmpty()
            ? code
            : (String) entry.get("message");
    return translated(id, params(entry));
  }

  /** @param text what it says now, or null for no change */
  private Map<String, Object> entry(Map<?, ?> raw, String text) {
    Map<String, Object> out = new LinkedHashMap<>(Values.object(raw));
    if (text != null) {
      out.put("message", text);
    }
    if (raw.get("details") instanceof List<?> details) {
      out.put("details", entries(details));
    }
    return out;
  }

  private List<Object> entries(List<?> errors) {
    List<Object> out = new ArrayList<>(errors.size());
    for (Object error : errors) {
      Map<?, ?> raw = entry(error);
      out.add(raw == null ? error : entry(raw, translated(raw)));
    }
    return out;
  }

  private static String top(Map<?, ?> entry) {
    return entry.get("path") instanceof String path && !path.isEmpty()
        ? path + ": " + entry.get("message")
        : String.valueOf(entry.get("message"));
  }
}
