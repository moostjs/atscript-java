package dev.atscript;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The texts of an app in other languages: labels and messages of its models, names of actions, and
 * reasons why something is refused. A Spring app has one as a bean:
 *
 * <pre>{@code
 * @Bean
 * Translator translator() {
 *   return Translator.of("en", Map.of("de", Map.of(
 *       "Customers", "Kunden",
 *       "MIN_LENGTH", "Mindestens {min} Zeichen")));
 * }
 * }</pre>
 *
 * <p>A text is known by itself, as the model has it; a message of the library by its code. Clients get
 * the language they ask for, and are told texts that have no translation as they are.
 */
public interface Translator {
  /** The languages, as {@code Accept-Language} names them; first the one the texts are written in. */
  List<String> languages();

  /**
   * A text in one of the {@link #languages}, or null when it has none: then it stays as it is. The same
   * is answered each time, as what is made of it is kept.
   *
   * @param id the text itself, or the code of a message
   * @param params the values that go into the message, by name
   */
  String translate(String id, Map<String, Object> params, String language);

  /**
   * One that has its texts in maps, by language: {@code {name}} in a text stands for a value.
   *
   * @param source the language the texts are written in
   */
  static Translator of(String source, Map<String, Map<String, String>> texts) {
    List<String> languages = new ArrayList<>(List.of(source));
    texts.keySet().stream().filter(one -> !one.equals(source)).sorted().forEach(languages::add);
    return new Translator() {
      @Override
      public List<String> languages() {
        return List.copyOf(languages);
      }

      @Override
      public String translate(String id, Map<String, Object> params, String language) {
        String text = texts.getOrDefault(language, Map.of()).get(id);
        return text == null ? null : Messages.format(text, params);
      }
    };
  }
}
