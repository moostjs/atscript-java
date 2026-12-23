package dev.atscript.arbac.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtType;
import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Scope;
import dev.atscript.arbac.Subject;
import dev.atscript.db.Database;
import dev.atscript.spring.AtPresetsController;
import dev.atscript.spring.AtscriptAutoConfiguration;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Presets where roles decide: what a role allows, and of that only what is the user's. */
class PresetsAccessTest {
  private static final String IN = "app=a&tableKey=t";
  private static final String PRESET =
      "{\"id\":\"%s\",\"type\":\"preset\",\"app\":\"a\",\"tableKey\":\"t\",\"public\":%s,\"data\":{\"label\":\"%1$s\"}}";

  private static String role;
  private static String user;

  private static final AtType<Served.Any> TYPE =
      new AtType<>(
          Served.Any.class,
          AtGraph.parse(Served.read("../presets/graph.json")).type("presets.as", "TablePreset"),
          row -> new Served.Any(Served.object(row)));

  @RestController
  @RequestMapping("/presets")
  static class Presets extends AtPresetsController<Served.Any> {
    Presets(Database database) {
      super(TYPE, database);
    }

    @Override
    protected String currentUser() {
      return user;
    }
  }

  private static DataSource empty() {
    try {
      Path file = Files.createTempFile("presets", ".db");
      file.toFile().deleteOnExit();
      Files.copy(
          Served.DIR.resolve("../presets/presets.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create().url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE").build();
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private interface Requests {
    MockHttpServletResponse send(String method, String at, String body) throws Exception;
  }

  private interface Work {
    void with(Requests requests) throws Exception;
  }

  private static void serve(Work work) {
    new WebApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                ArbacAutoConfiguration.class, AtscriptAutoConfiguration.class,
                DataSourceAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class,
                WebMvcAutoConfiguration.class))
        .withBean(DataSource.class, PresetsAccessTest::empty)
        .withBean(
            Arbac.class,
            () ->
                new Arbac<>(
                    List.of(
                        Role.<String>named("all").allow("TablePreset", "*"),
                        Role.<String>named("reader")
                            .use(Access.<String>to("TablePreset").read()),
                        Role.<String>named("some")
                            .use(
                                Access.<String>to("TablePreset")
                                    .scope(who -> Scope.where(Map.of("label", "one")))
                                    .read()))))
        .withBean(
            CurrentSubject.class, () -> () -> new Subject<>(user, List.of(role), () -> user))
        .withUserConfiguration(Presets.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).build();
              work.with(
                  (method, at, body) -> {
                    MockHttpServletRequestBuilder request =
                        MockMvcRequestBuilders.request(HttpMethod.valueOf(method), "/presets" + at);
                    return mvc.perform(
                            body == null
                                ? request
                                : request.contentType("application/json").content(body))
                        .andReturn()
                        .getResponse();
                  });
            });
  }

  private static void as(String who, String withRole) {
    user = who;
    role = withRole;
  }

  @Test
  void bothDecide() {
    serve(
        requests -> {
          as("ann", "all");
          for (String id : List.of("one", "two", "three")) {
            assertThat(
                    requests.send("POST", "", PRESET.formatted(id, !id.equals("two"))).getStatus())
                .isEqualTo(201);
          }
          assertThat(requests.send("GET", "/capabilities?" + IN, null).getStatus()).isEqualTo(200);
          assertThat(labels(requests)).containsExactly("one", "three", "two");
          as("bob", "all");
          assertThat(labels(requests)).containsExactly("one", "three");
          assertThat(requests.send("DELETE", "/one", null).getStatus()).isEqualTo(404);
          as("ann", "some");
          assertThat(labels(requests)).containsExactly("one");
          assertThat(requests.send("GET", "/one/two", null).getStatus()).isEqualTo(404);
        });
  }

  /** (and nothing is told of the presets there are) */
  @Test
  void theRoleDecidesFirst() {
    serve(
        requests -> {
          as("ann", "reader");
          assertThat(labels(requests)).isEmpty();
          for (String body : List.of(PRESET.formatted("one", true), "{}", "[]")) {
            assertRefused(requests.send("POST", "", body));
            assertRefused(requests.send("PATCH", "", body));
            assertRefused(requests.send("PUT", "", body));
          }
          assertRefused(requests.send("DELETE", "/one", null));
          assertRefused(requests.send("GET", "/capabilities?" + IN, null));
          as("ann", "none");
          assertRefused(requests.send("GET", "/query?" + IN, null));
          assertRefused(requests.send("GET", "/query", null));
        });
  }

  private static void assertRefused(MockHttpServletResponse response) throws Exception {
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(403);
  }

  private static List<Object> labels(Requests requests) throws Exception {
    MockHttpServletResponse response =
        requests.send("GET", "/query?" + IN + "&$sort=label&$select=label", null);
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
    return ((List<?>) AtJson.parse(response.getContentAsString()))
        .stream().map(row -> Served.object(row).get("label")).toList();
  }
}
