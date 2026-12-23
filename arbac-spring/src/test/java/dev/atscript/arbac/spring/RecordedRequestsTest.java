package dev.atscript.arbac.spring;

import static dev.atscript.arbac.spring.Served.canonical;
import static dev.atscript.arbac.spring.Served.object;
import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Recorded;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Subject;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.Differences;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.beans.factory.support.BeanDefinitionBuilder;
import org.springframework.beans.factory.support.BeanDefinitionRegistry;
import org.springframework.beans.factory.support.BeanDefinitionRegistryPostProcessor;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.autoconfigure.WebMvcRegistrations;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * A part of the requests the rules are tested with ({@code PermissionsTest}), sent to the controllers
 * of an app that has nothing but the starter, its roles and who is signed in.
 */
@SpringBootTest(properties = "spring.main.banner-mode=off")
class RecordedRequestsTest {
  private static final Map<String, Object> GOLDEN = object(AtJson.parse(Served.read("arbac.json")));

  private static final List<?> CASES = ((List<?>) GOLDEN.get("cases")).subList(0, 30);

  /** The user of the case at hand. */
  private static Subject<Map<String, Object>> now;

  @SpringBootConfiguration
  @EnableAutoConfiguration
  static class App {
    @Bean
    DataSource tables() {
      return Served.copy();
    }

    /** Those of all cases. */
    @Bean
    Arbac<Map<String, Object>> roles() {
      List<Role<Map<String, Object>>> out = new ArrayList<>();
      for (int i = 0; i < CASES.size(); i++) {
        out.addAll(Recorded.roles(object(CASES.get(i)), i + "."));
      }
      return new Arbac<>(out);
    }

    @Bean
    CurrentSubject<Map<String, Object>> user() {
      return () -> now;
    }

    @Bean
    static WebMvcRegistrations byName() {
      return new WebMvcRegistrations() {
        @Override
        public RequestMappingHandlerMapping getRequestMappingHandlerMapping() {
          return new Served.ByName();
        }
      };
    }

    @Bean
    static BeanDefinitionRegistryPostProcessor controllers() {
      return new BeanDefinitionRegistryPostProcessor() {
        @Override
        public void postProcessBeanDefinitionRegistry(BeanDefinitionRegistry registry) {
          object(GOLDEN.get("mounts"))
              .forEach(
                  (name, mount) -> {
                    AtTable table = AtTable.of(Served.type(name).node());
                    BeanDefinition bean =
                        BeanDefinitionBuilder.genericBeanDefinition(
                                table.view() && table.entry() == null
                                    ? ViewController.class
                                    : TableController.class)
                            .addConstructorArgValue(name)
                            .addConstructorArgReference("atscriptDatabase")
                            .getBeanDefinition();
                    registry.registerBeanDefinition("/" + mount, bean);
                  });
        }
      };
    }
  }

  @RestController
  static class TableController extends AtTableController<Served.Any> {
    private final String type;

    TableController(String type, Database database) {
      super(Served.type(type), database);
      this.type = type;
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      Served.compute(type, rows, fields);
    }
  }

  @RestController
  static class ViewController extends AtReadOnlyTableController<Served.Any> {
    private final String type;

    ViewController(String type, Database database) {
      super(Served.type(type), database);
      this.type = type;
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      Served.compute(type, rows, fields);
    }
  }

  @Autowired private WebApplicationContext app;
  @Autowired private Database database;

  private static final class Undo extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  @Test
  void theyAreAnsweredAsTheTypeScriptControllersDo() throws Exception {
    MockMvc mvc = MockMvcBuilders.webAppContextSetup(app).build();
    List<String> wrong = new ArrayList<>();
    int asked = 0;
    for (int at = 0; at < CASES.size(); at++) {
      Map<String, Object> one = object(CASES.get(at));
      now = Recorded.subject(one, at + ".");
      for (Object answer : (List<?>) one.get("answers")) {
        List<?> given = (List<?>) answer;
        String expected =
            given.get(4)
                + " "
                + canonical(
                    (String)
                        ((List<?>) GOLDEN.get("texts")).get(((Number) given.get(5)).intValue()));
        String[] got = new String[1];
        try {
          database.transaction(
              () -> {
                got[0] = ask(mvc, given);
                throw new Undo();
              });
        } catch (Undo e) {
          // (as meant)
        }
        asked++;
        if (!same(expected, got[0]) && !meant(given, expected, got[0])) {
          wrong.add(at + " " + given.subList(0, 4) + "\n  expected " + expected + "\n  got      " + got[0]);
        }
      }
    }
    assertThat(asked).isGreaterThan(2000);
    assertThat(wrong.subList(0, Math.min(wrong.size(), 20))).as("of " + wrong.size()).isEmpty();
  }

  /** (ids and times are not those of the recording) */
  private static boolean same(String expected, String got) {
    return expected.startsWith("201") ? got.startsWith("201") : expected.equals(got);
  }

  private static boolean meant(List<?> given, String expected, String got) {
    return got.length() > 4 && Differences.meant(
        AtTable.of(Served.type((String) given.get(0)).node()),
        (String) given.get(1), (String) given.get(2), given.get(3), expected, got);
  }

  private static String ask(MockMvc mvc, List<?> given) {
    String mount = (String) object(GOLDEN.get("mounts")).get(given.get(0));
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.request(HttpMethod.valueOf((String) given.get(1)), URI.create("/"))
            .with(raw("/" + mount + given.get(2)));
    // (a body that is null is sent as that)
    if (given.get(3) != null || Set.of("POST", "PUT", "PATCH").contains(given.get(1))) {
      request
          .contentType("application/json")
          .content(AtJson.write(given.get(3)).getBytes(StandardCharsets.UTF_8));
    }
    try {
      MockHttpServletResponse response = mvc.perform(request).andReturn().getResponse();
      return response.getStatus()
          + " "
          + canonical(response.getContentAsString(StandardCharsets.UTF_8));
    } catch (Exception e) {
      return "500 " + e;
    }
  }

  /** The address as it is sent: some are wrong on purpose, and a URI of Java would refuse them. */
  private static RequestPostProcessor raw(String text) {
    int at = text.indexOf('?');
    String path = at < 0 ? text : text.substring(0, at);
    return request -> {
      request.setRequestURI(path);
      request.setQueryString(at < 0 ? null : text.substring(at + 1));
      return request;
    };
  }
}
