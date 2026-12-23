package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.Translator;
import dev.atscript.pilot.CustomerControllerTest.OneCustomer;
import java.util.Map;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

/** What clients are told in their language, and which one that is. */
class TranslatorTest {
  @TestConfiguration
  @Import(OneCustomer.class)
  static class German {
    @Bean
    Translator translator() {
      return Translator.of(
          "en",
          Map.of(
              "de",
              Map.of(
                  "Customers", "Kunden",
                  "Make gold", "Vergolden",
                  "Note", "Notiz",
                  "UNKNOWN_FIELD", "Kein Feld \"{field}\"",
                  "MIN_LENGTH", "Mindestens {min} Zeichen")));
    }
  }

  @Nested
  @SpringBootTest(classes = {PilotApplication.class, German.class})
  @AutoConfigureMockMvc
  class ByHeader {
    @Autowired private MockMvcTester mvc;

    private MvcTestResult get(String path, String language) {
      return mvc.get().uri("/api/customers" + path).header("Accept-Language", language).exchange();
    }

    @Test
    void servesEachLanguageAsItIsKnown() {
      MvcTestResult german = get("/meta", "de-CH, en;q=0.5");
      assertThat(german)
          .bodyText()
          .contains("\"Kunden\"", "\"Vergolden\"", "\"MIN_LENGTH\":\"Mindestens {min} Zeichen\"");
      assertThat(String.join(", ", german.getResponse().getHeaders("Vary")))
          .isEqualTo("Accept-Language, Authorization, Cookie");
      MvcTestResult english = get("/meta", "fr");
      assertThat(english).bodyText().contains("\"Customers\"").doesNotContain("$i18n");
      assertThat(english.getResponse().getHeader("ETag"))
          .isNotEqualTo(german.getResponse().getHeader("ETag"));
      assertThat(get("/meta/form/CustomerNote", "de")).bodyText().contains("\"Notiz\"");
    }

    @Test
    void saysWhatIsWrong() {
      assertThat(get("/query?nope=1", "de"))
          .hasStatus(400)
          .bodyText()
          .contains("\"message\":\"Kein Feld \\\"nope\\\"\"");
    }
  }

  @Nested
  @SpringBootTest(
      classes = {PilotApplication.class, German.class},
      properties = {"spring.web.locale-resolver=fixed", "spring.web.locale=de-AT"})
  @AutoConfigureMockMvc
  class AsTheAppSays {
    @Autowired private MockMvcTester mvc;

    @Test
    void asksItsLocaleResolver() {
      MvcTestResult meta =
          mvc.get().uri("/api/customers/meta").header("Accept-Language", "en").exchange();
      assertThat(meta).bodyText().contains("\"Kunden\"");
      assertThat(meta).headers().hasValue("Vary", "Authorization, Cookie");
    }
  }
}
