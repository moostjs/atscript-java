package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;

import dev.atscript.db.ActionRules;
import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Sql;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import dev.atscript.pilot.models.Customer;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtTableController;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A table whose rules come from the user Spring Security signed in. */
@SpringBootTest
@AutoConfigureMockMvc
class SecuredTableTest {
  private static final Map<String, Object> ROW =
      Map.of(
          "id", 7L, "name", "Ann", "email", "ann@example.com", "level", "gold", "newsletter", true,
          "address__city", "Utrecht", "address__country", "NL", "stays", 3L, "spent", "10.50");

  static final List<Sql> STATEMENTS = new ArrayList<>();

  /** Clerks see the customers of their country without the email, and only change those. */
  @RestController
  @RequestMapping("/api/clients")
  static class ClientController extends AtTableController<Customer> {
    ClientController(Database database) {
      super(Customer.TYPE, database);
    }

    private static boolean manager() {
      return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
          .anyMatch(granted -> "ROLE_MANAGER".equals(granted.getAuthority()));
    }

    @Override
    protected ReadRules rules() {
      if (manager()) {
        return ReadRules.ALL;
      }
      String country = SecurityContextHolder.getContext().getAuthentication().getName();
      return new ReadRules() {
        @Override
        public boolean visible(String path) {
          return !path.equals("email");
        }

        @Override
        public Map<String, Object> scope() {
          return Map.of("address.country", country);
        }
      };
    }

    @Override
    protected WriteRules writeRules() {
      return new WriteRules() {
        @Override
        public void allow(WriteAction action) {
          if (!manager() && action != WriteAction.UPDATE) {
            throw new AccessDeniedException("Only for managers");
          }
        }
      };
    }

    @Override
    protected Set<WriteAction> writable() {
      return manager() ? super.writable() : Set.of(WriteAction.UPDATE);
    }

    @Override
    protected ActionRules actionRules() {
      boolean manager = manager();
      return new ActionRules() {
        @Override
        public boolean allows(String action) {
          return manager || !action.equals("close");
        }
      };
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close")
    void close(@ActionId long id) {}

    /** (Spring wraps the controller for this: only the wrapper knows of the annotation) */
    @PreAuthorize("hasRole('MANAGER')")
    @PostMapping("/actions/merge")
    @AtAction(value = "merge", label = "Merge")
    public void merge(@ActionId long id) {}
  }

  @TestConfiguration
  @EnableMethodSecurity
  static class Config {
    @Bean
    ClientController clients(Database database) {
      return new ClientController(database);
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
      return http.authorizeHttpRequests(all -> all.anyRequest().authenticated())
          .httpBasic(Customizer.withDefaults())
          // (as the documentation says: what a page of another site can send is a form)
          .csrf(
              csrf ->
                  csrf.requireCsrfProtectionMatcher(
                      request ->
                          request.getMethod().equals("POST")
                              && (request.getContentType() == null
                                  || !request.getContentType().startsWith("application/json"))))
          .build();
    }

    @Bean
    UserDetailsService users() {
      return new InMemoryUserDetailsManager(
          User.withUsername("NL").password("{noop}x").roles("CLERK").build(),
          User.withUsername("boss").password("{noop}x").roles("MANAGER").build());
    }

    @Bean
    Database database() {
      return new Database() {
        @Override
        public List<Object[]> select(Sql sql, List<AtColumn> columns) {
          STATEMENTS.add(sql);
          return List.<Object[]>of(columns.stream().map(c -> ROW.get(c.name())).toArray());
        }

        @Override
        public long count(Sql sql) {
          STATEMENTS.add(sql);
          return 1;
        }

        @Override
        public long update(Sql sql) {
          STATEMENTS.add(sql);
          return 1;
        }

        @Override
        public <T> T transaction(Supplier<T> work) {
          return work.get();
        }

        @Override
        public String columnType(AtTable table, AtColumn column) {
          return column.sqlType();
        }
      };
    }
  }

  @Autowired private MockMvcTester mvc;

  @BeforeEach
  void forget() {
    STATEMENTS.clear();
  }

  private MvcTestResult as(String user, HttpMethod method, String path, String body) {
    var request = mvc.method(method).uri("/api/clients" + path);
    if (user != null) {
      request.with(httpBasic(user, "x"));
    }
    if (body != null) {
      request.contentType(MediaType.APPLICATION_JSON).content(body);
    }
    return request.exchange();
  }

  private MvcTestResult get(String user, String path) {
    return as(user, HttpMethod.GET, path, null);
  }

  @Test
  void answersNobodyWithoutAUser() {
    for (String path : List.of("/meta", "/query", "/pages", "/one/7")) {
      assertThat(get(null, path)).hasStatus(401);
    }
    assertThat(as(null, HttpMethod.DELETE, "/7", null)).hasStatus(401);
    assertThat(STATEMENTS).isEmpty();
  }

  @Test
  void refusesWhatAPageOfAnotherSiteCanSend() {
    String row = "{\"name\":\"Bea\"}";
    for (String type : new String[] {null, "text/plain", "application/x-www-form-urlencoded", "multipart/form-data"}) {
      var request = mvc.post().uri("/api/clients").with(httpBasic("boss", "x")).content(row);
      if (type != null) {
        request.contentType(type);
      }
      assertThat(request.exchange().getResponse().getStatus()).as(type).isIn(401, 403);
    }
    assertThat(STATEMENTS).isEmpty();
  }

  @Test
  void showsEachUserTheirRowsAndFields() {
    assertThat(get("boss", "/query?$select=email"))
        .bodyText()
        .isEqualTo("[{\"email\":\"ann@example.com\",\"id\":7}]");
    assertThat(get("NL", "/query?$select=name"))
        .bodyText()
        .isEqualTo("[{\"name\":\"Ann\",\"id\":7}]");
    assertThat(STATEMENTS.get(0).params()).doesNotContain("NL");
    assertThat(STATEMENTS.get(1).params()).contains("NL");
    assertThat(get("NL", "/query?$select=email")).hasStatus(400);
    assertThat(get("NL", "/query")).bodyText().doesNotContain("email");
  }

  @Test
  void describesToEachUserWhatTheyMayDo() {
    // (the clerk last: what a manager was told is not kept for others)
    assertThat(get("boss", "/meta"))
        .bodyText()
        .contains("\"email\"", "\"close\"", "\"insert\"", "\"remove\"");
    assertThat(get("NL", "/meta"))
        .bodyText()
        .contains("\"update\"")
        .doesNotContain("\"email\"", "\"close\"", "\"insert\"", "\"remove\"");
    assertThat(get("NL", "/meta")).headers().hasValue("Vary", "Authorization, Cookie");
  }

  @Test
  void refusesWhatAUserMayNotDo() {
    assertThat(as("NL", HttpMethod.DELETE, "/7", null)).hasStatus(403);
    assertThat(STATEMENTS).isEmpty();
    assertThat(as("NL", HttpMethod.PATCH, "", "{\"id\":7,\"name\":\"Bea\"}")).hasStatusOk();
    assertThat(STATEMENTS.get(0).params()).contains("Bea", "NL");
    assertThat(as("boss", HttpMethod.DELETE, "/7", null)).hasStatusOk();
  }

  @Test
  void asksForActions() {
    String one = "{\"ids\":{\"id\":7}}";
    for (String action : List.of("close", "merge")) {
      String path = "/actions/" + action;
      assertThat(as(null, HttpMethod.POST, path, one)).hasStatus(401);
      assertThat(as("NL", HttpMethod.POST, path, one).getResponse().getStatus())
          .as(action)
          .isIn(403, 404);
      assertThat(as("boss", HttpMethod.POST, path, one)).hasStatus2xxSuccessful();
    }
  }
}
