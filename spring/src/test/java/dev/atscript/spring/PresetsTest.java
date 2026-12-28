package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

/**
 * Presets answer several users as the controller of TypeScript does: the recorded requests, one
 * after the other, on a database that is empty at first.
 */
@SpringBootTest(properties = "spring.main.banner-mode=off")
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class PresetsTest {
  private static final Path DIR =
      Path.of(System.getProperty("presets.dir", "../conformance/golden/presets"));

  record Preset(Map<String, Object> toMap) implements AtModel {}

  private static final AtType<Preset> TYPE =
      new AtType<>(
          Preset.class,
          AtGraph.parse(read("graph.json")).type("presets.as", "TablePreset"),
          row -> new Preset(object(row)));

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({Recorded.class, Plain.class})
  static class App {
    @Bean
    DataSource presets() throws IOException {
      Path file = Files.createTempFile("presets", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("presets.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }
  }

  /** As that of conformance/presets.ts. */
  @RestController
  @RequestMapping("/presets")
  static class Recorded extends AtPresetsController<Preset> {
    Recorded(Database database) {
      super(TYPE, database);
    }

    @Override
    protected int presetLimit(String app, String tableKey, String user) {
      return tableKey.equals("orders") ? 3 : 5;
    }

    @Override
    protected boolean canPublish(String app, String tableKey, String user) {
      return !app.equals("crm") || !user.equals("cy");
    }

    @Override
    protected String userLabel(String user) {
      return user.equals("bob") ? null : user.toUpperCase(Locale.ROOT);
    }
  }

  @RestController
  @RequestMapping("/plain")
  static class Plain extends AtPresetsController<Preset> {
    Plain(Database database) {
      super(TYPE, database);
    }
  }

  @Autowired private WebApplicationContext context;
  private MockMvc mvc;

  @BeforeEach
  void serve() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
  }

  @Test
  void answersAsTheTypeScriptController() throws Exception {
    List<?> requests = (List<?>) AtJson.parse(read("requests.json"));
    List<String> differences = new ArrayList<>();
    for (Object one : requests) {
      List<?> request = (List<?>) one;
      Object body = request.get(3);
      MockHttpServletResponse got =
          send(
              (String) request.get(0),
              (String) request.get(1),
              (String) request.get(2),
              body == null ? null : AtJson.write(body));
      String expected =
          (request.get(4) + " " + AtJson.write(plain(request.get(5))))
              // (without a bean that makes vectors, Java does not offer to search by them)
              .replace("\"vector\",\"threshold\",", "");
      String text = got.getContentAsString(StandardCharsets.UTF_8);
      String answered =
          got.getStatus() + " " + (text.isEmpty() ? "null" : AtJson.write(plain(AtJson.parse(text))));
      if (!expected.equals(answered)) {
        differences.add(
            AtJson.write(request.subList(0, 4)) + "\n  expected " + expected + "\n  got      "
                + answered);
      }
    }
    assertThat(requests).hasSizeGreaterThan(1000);
    assertThat(differences.size() + " differ\n" + String.join("\n", differences.subList(0, Math.min(12, differences.size()))))
        .isEqualTo("0 differ\n");
  }

  @Test
  void nobodyHasPresets() throws Exception {
    for (String at :
        List.of("query?app=a&tableKey=t", "one/x", "capabilities?app=a&tableKey=t")) {
      assertThat(send(null, "GET", "/plain/" + at, null).getStatus()).as(at).isEqualTo(401);
    }
    String row = "{\"type\":\"appConf\",\"app\":\"a\",\"data\":{}}";
    assertThat(send(null, "POST", "/plain", row).getStatus()).isEqualTo(401);
    assertThat(send(null, "DELETE", "/plain/x", null).getStatus()).isEqualTo(401);
    assertThat(send(null, "GET", "/plain/meta", null).getStatus()).isEqualTo(200);
  }

  @Test
  void aNewPresetGetsAnIdAndComesBack() throws Exception {
    String row =
        "{\"type\":\"preset\",\"app\":\"a\",\"tableKey\":\"t\",\"data\":{\"label\":\"Mine\"}}";
    MockHttpServletResponse stored =
        mvc.perform(
                request("ann", "POST", "/plain", row).header("Prefer", "return=representation"))
            .andReturn()
            .getResponse();
    Map<String, Object> answer = object(AtJson.parse(stored.getContentAsString()));
    assertThat((String) answer.get("insertedId")).hasSize(36);
    assertThat(object(answer.get("row")))
        .containsEntry("user", "ann")
        .containsEntry("label", "Mine")
        .containsEntry("id", answer.get("insertedId"));
    assertThat(send("ann", "GET", "/plain/capabilities?app=a&tableKey=t", null).getContentAsString())
        .isEqualTo(
            "{\"canPublish\":true,\"presetLimit\":10,\"userId\":\"ann\",\"aspects\":[\"columns\",\"filters\","
                + "\"filterOps\",\"sorters\",\"itemsPerPage\",\"grouping\",\"charts\"]}");
  }

  private MockHttpServletResponse send(String user, String method, String at, String body)
      throws Exception {
    return mvc.perform(request(user, method, at, body)).andReturn().getResponse();
  }

  private static MockHttpServletRequestBuilder request(
      String user, String method, String at, String body) {
    // (as a client writes it: the recorded addresses are not all encoded)
    URI uri = URI.create(at.replace("{", "%7B").replace("}", "%7D").replace("^", "%5E"));
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.request(HttpMethod.valueOf(method), uri);
    if (user != null) {
      request.with(
          sent -> {
            sent.setRemoteUser(user);
            return sent;
          });
    }
    return body == null
        ? request
        : request.contentType("application/json").content(body.getBytes(StandardCharsets.UTF_8));
  }

  /** With its keys in order, and without the times. */
  private static Object plain(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(PresetsTest::plain).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new TreeMap<>();
      map.forEach(
          (key, one) ->
              out.put(
                  (String) key,
                  (key.equals("createdAt") || key.equals("updatedAt")) && one instanceof Number
                      ? "time"
                      : plain(one)));
      return out;
    }
    return value;
  }

  private static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }
}
