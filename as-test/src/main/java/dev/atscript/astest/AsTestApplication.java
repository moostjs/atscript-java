package dev.atscript.astest;

import dev.atscript.AtJson;
import dev.atscript.Translator;
import dev.atscript.db.FieldCipher;
import dev.atscript.spring.OfflineOwner;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

/** Serves the tables of the {@code as-test} repository as its TypeScript server does. */
@SpringBootApplication
public class AsTestApplication {
  public static void main(String[] args) {
    SpringApplication.run(AsTestApplication.class, args);
  }

  @Bean
  @SuppressWarnings("unchecked")
  Translator translator() throws IOException {
    try (InputStream in = getClass().getResourceAsStream("/german.json")) {
      String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      return Translator.of("en", Map.of("de", (Map<String, String>) AtJson.parse(json)));
    }
  }

  /** Whom the rows a browser may keep are for. */
  @Bean
  OfflineOwner offlineOwner() {
    return () -> Request.header("x-user");
  }

  /** (the keys of {@code TEST_ENCRYPTION} there) */
  @Bean
  FieldCipher cipher() {
    return new FieldCipher(
        "test-k1",
        Map.of(
            "test-k1", "9f86d081884c7d659a2feaa0c55ad015a3bf4f1b2b0b822cd15d6c15b0f00a08",
            "test-k2", "60303ae22b998861bce3b28f33eec1be758a213c86c93c076dbe9f558c11c752"));
  }
}
