package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.db.ActionRules;
import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Sql;
import dev.atscript.pilot.models.Customer;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtActionsFrom;
import dev.atscript.spring.AtReadOnlyTableController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Whoever may not run an action by its own URL cannot do so by a view that offers it. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class OfferedActionsTest {
  private static final Map<String, Object> ROW =
      Map.of(
          "id", 7L, "name", "Ann", "email", "ann@example.com", "level", "gold", "newsletter", true,
          "address__city", "Utrecht", "address__country", "NL", "stays", 3L, "spent", "10.50");

  static final List<String> CALLS = new CopyOnWriteArrayList<>();

  @RestController
  @RequestMapping("/api/accounts")
  static class AccountController extends AtReadOnlyTableController<Customer> {
    AccountController(Database database) {
      super(Customer.TYPE, database);
    }

    private static void called(String action, List<Long> ids) {
      CALLS.add(
          SecurityContextHolder.getContext().getAuthentication().getName() + " " + action + ids);
    }

    @PostMapping("/actions/greet")
    @AtAction(value = "greet", label = "Greet", queryTarget = true)
    void greet(@ActionId List<Long> ids) {
      called("greet", ids);
    }

    /** (only the rules for URLs keep clerks out) */
    @PostMapping("/managed/close")
    @AtAction(value = "close", label = "Close", queryTarget = true)
    void close(@ActionId List<Long> ids) {
      called("close", ids);
    }

    @PreAuthorize("hasRole('MANAGER')")
    @PostMapping("/actions/merge")
    @AtAction(value = "merge", label = "Merge", queryTarget = true)
    public void merge(@ActionId List<Long> ids) {
      called("merge", ids);
    }
  }

  /** Its rules refuse clerks altogether. */
  @RestController
  @RequestMapping("/api/ledgers")
  static class LedgerController extends AtReadOnlyTableController<Customer> {
    LedgerController(Database database) {
      super(Customer.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      if (SecurityContextHolder.getContext().getAuthentication().getName().equals("clerk")) {
        throw new AccessDeniedException("Only for managers");
      }
      return ReadRules.ALL;
    }

    @Override
    protected ActionRules actionRules() {
      return ActionRules.ALL;
    }

    @PostMapping("/actions/book")
    @AtAction(value = "book", label = "Book", queryTarget = true)
    void book(@ActionId List<Long> ids) {
      AccountController.called("book", ids);
    }
  }

  @RestController
  @RequestMapping("/api/board")
  @AtActionsFrom(value = AccountController.class, ids = "id")
  @AtActionsFrom(value = LedgerController.class, ids = "id")
  static class BoardController extends AtReadOnlyTableController<Customer> {
    BoardController(Database database) {
      super(Customer.TYPE, database);
    }
  }

  @TestConfiguration
  @EnableMethodSecurity
  static class Config {
    @Bean
    AccountController accounts(Database database) {
      return new AccountController(database);
    }

    @Bean
    LedgerController ledgers(Database database) {
      return new LedgerController(database);
    }

    @Bean
    BoardController board(Database database) {
      return new BoardController(database);
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
      return http.authorizeHttpRequests(
              all ->
                  all.requestMatchers(HttpMethod.POST, "/api/accounts/managed/**")
                      .hasRole("MANAGER")
                      .anyRequest()
                      .authenticated())
          .httpBasic(Customizer.withDefaults())
          .csrf(csrf -> csrf.disable())
          .build();
    }

    @Bean
    UserDetailsService users() {
      return new InMemoryUserDetailsManager(
          User.withUsername("clerk").password("{noop}x").roles("CLERK").build(),
          User.withUsername("boss").password("{noop}x").roles("MANAGER").build());
    }

    @Bean
    Database database() {
      return new Database() {
        @Override
        public List<Object[]> select(Sql sql, List<AtColumn> columns) {
          return List.<Object[]>of(columns.stream().map(c -> ROW.get(c.name())).toArray());
        }

        @Override
        public long count(Sql sql) {
          return 1;
        }

        @Override
        public long update(Sql sql) {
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

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  @BeforeEach
  void forget() {
    CALLS.clear();
  }

  private HttpResponse<String> as(String user, String path, String body) throws Exception {
    String basic = Base64.getEncoder().encodeToString((user + ":x").getBytes(StandardCharsets.UTF_8));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Authorization", "Basic " + basic);
    if (body != null) {
      request.header("Content-Type", "application/json").POST(BodyPublishers.ofString(body));
    }
    return client.send(request.build(), BodyHandlers.ofString());
  }

  private HttpResponse<String> run(String user, String action) throws Exception {
    return as(user, "/api/board/delegated-actions/" + action, "{\"query\":{\"q\":\"\"}}");
  }

  @Test
  void runsAsTheUserOfTheRequest() throws Exception {
    HttpResponse<String> answer = run("clerk", "greet");
    assertThat(answer.statusCode()).isEqualTo(201);
    assertThat(answer.body())
        .isEqualTo("{\"matched\":1,\"processed\":1,\"skipped\":[],\"failed\":[]}");
    for (String action : List.of("close", "merge", "book")) {
      assertThat(run("boss", action).statusCode()).as(action).isEqualTo(201);
    }
    assertThat(CALLS).containsExactly("clerk greet[7]", "boss close[7]", "boss merge[7]", "boss book[7]");
  }

  @Test
  void asksTheRulesForTheUrlAndTheMethod() throws Exception {
    for (String action : List.of("close", "merge")) {
      HttpResponse<String> own =
          as(
              "clerk",
              "/api/accounts/" + (action.equals("close") ? "managed" : "actions") + "/" + action,
              "{\"ids\":[{\"id\":7}]}");
      HttpResponse<String> offered = run("clerk", action);
      assertThat(own.statusCode()).as(action).isEqualTo(403);
      assertThat(offered.statusCode()).as(action).isEqualTo(403);
      assertThat(offered.headers().firstValue("Content-Type"))
          .isEqualTo(own.headers().firstValue("Content-Type"));
    }
    assertThat(run("nobody", "greet").statusCode()).isEqualTo(401);
    assertThat(CALLS).isEmpty();
  }

  @Test
  void offersNothingOfATableThatRefusesTheUser() throws Exception {
    assertThat(as("boss", "/api/board/meta", null).body()).contains("\"greet\"", "\"book\"");
    assertThat(as("clerk", "/api/board/meta", null).body())
        .contains("\"greet\"")
        .doesNotContain("\"book\"");
    assertThat(as("clerk", "/api/board/query?$actions=true&$select=name", null).body())
        .isEqualTo(
            "[{\"name\":\"Ann\",\"id\":7,\"$actions\":[\"greet\",\"close\",\"merge\"]}]");
    HttpResponse<String> book = run("clerk", "book");
    assertThat(book.statusCode()).isEqualTo(403);
    assertThat(book.body()).contains("ACTION_FORBIDDEN");
    assertThat(CALLS).isEmpty();
  }
}
