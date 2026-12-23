package dev.atscript.internal;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What of the metadata of served types is text for people, as the generator found it. (An annotation
 * holds the same in all models of an app: they share the plugin it is from.)
 */
public final class UserTexts {
  private static final Map<String, Object> KEYS = new ConcurrentHashMap<>();
  private static final Map<String, List<String>> EXPRESSIONS = new ConcurrentHashMap<>();

  private UserTexts() {}

  /** Adds the {@code texts} of a model graph. */
  @SuppressWarnings("unchecked")
  public static void add(Map<String, Object> texts) {
    KEYS.putAll((Map<String, Object>) texts.getOrDefault("keys", Map.of()));
    EXPRESSIONS.putAll(
        (Map<String, List<String>>) texts.getOrDefault("expressions", Map.of()));
  }

  /**
   * Where the value of an annotation holds text: {@code true} for the value itself, {@code
   * "expression"} for the source of a function, a list of its fields (<code>name()</code> for one that
   * is such a source), or null for nowhere.
   */
  public static Object of(String annotation) {
    return KEYS.get(annotation);
  }

  /** The texts in the source of a function clients evaluate. */
  public static List<String> in(String expression) {
    return EXPRESSIONS.getOrDefault(expression, List.of());
  }
}
