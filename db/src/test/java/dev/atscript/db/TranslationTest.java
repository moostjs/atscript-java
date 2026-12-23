package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.Translator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class TranslationTest {
  private static Map<String, Object> golden;
  private static Translator translator;

  @BeforeAll
  @SuppressWarnings("unchecked")
  static void read() throws IOException {
    golden = Values.object(AtJson.parse(Files.readString(Path.of("../conformance/golden/i18n.json"))));
    AtGraph.parse(AtJson.write(golden.get("graph")));
    translator =
        Translator.of("en", (Map<String, Map<String, String>>) golden.get("dictionaries"));
  }

  private static List<Map<String, Object>> recorded(String name) {
    return ((List<?>) golden.get(name)).stream().map(Values::object).toList();
  }

  @Test
  void servesTypesAsTheTypeScriptServer() {
    for (Map<String, Object> one : recorded("served")) {
      String url = (String) one.get("url");
      String language = (String) one.get("language");
      Translation translation = new Translation(translator, language);
      Object source = one.get("source");
      Object answer =
          url.contains("/form/")
              ? translation.form(source)
              : translation.meta(Values.object(source));
      assertEquals(
          Values.canonical(one.get("answer")), Values.canonical(answer), url + " " + language);
    }
  }

  @Test
  void answersErrorsAsTheTypeScriptServer() {
    Translation translation = new Translation(translator, "de");
    for (Map<String, Object> one : recorded("errors")) {
      Map<String, Object> source = Values.object(one.get("source"));
      assertEquals(
          Values.canonical(one.get("answer")),
          Values.canonical(translation.error(source)),
          () -> AtJson.write(source));
    }
  }

  @Test
  @SuppressWarnings("unchecked")
  void picksTheLanguageTheTypeScriptServerPicks() {
    for (Object raw : (List<?>) golden.get("languages")) {
      List<?> one = (List<?>) raw;
      List<String> offered = (List<String>) one.get(0);
      assertEquals(one.get(2), Languages.best(offered, (String) one.get(1)), one::toString);
    }
  }

  @Test
  void leavesATextWhenTheTranslatorFails() {
    Translator broken =
        new Translator() {
          @Override
          public List<String> languages() {
            return List.of("en", "de");
          }

          @Override
          public String translate(String id, Map<String, Object> params, String language) {
            throw new IllegalStateException("no texts");
          }
        };
    assertSame("Name", new Translation(broken, "de").text("Name"));
  }
}
