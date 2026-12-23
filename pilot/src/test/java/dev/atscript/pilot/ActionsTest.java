package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRules;
import dev.atscript.db.ActionRun;
import dev.atscript.db.ActionTarget;
import dev.atscript.db.Database;
import dev.atscript.db.TableAction.Level;
import dev.atscript.pilot.CustomerControllerTest.OneCustomer;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.CustomerNote;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtClientAction;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtRefusal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Methods as actions: how they are declared, called and answered. */
@SpringBootTest
@AutoConfigureMockMvc
class ActionsTest {
  @RestController
  @RequestMapping("/api/desk")
  @AtClientAction(value = "map", label = "Map", level = Level.ROW, fields = "address")
  @AtClientAction(value = "print", label = "Print", level = Level.TABLE, post = "/print")
  static class DeskController extends AtReadOnlyTableController<Customer> {
    final List<Object> calls = new ArrayList<>();

    DeskController(Database database) {
      super(Customer.TYPE, database);
    }

    @Override
    protected ActionRules actionRules() {
      return new ActionRules() {
        @Override
        public boolean allows(String action) {
          return !action.equals("secret");
        }
      };
    }

    @Override
    protected void decorateRows(List<Map<String, Object>> rows) {
      rows.forEach(row -> row.put("$can", ((List<?>) row.get("$actions")).size()));
    }

    @PostMapping("/actions/count")
    @AtAction(value = "count", label = "Count")
    Map<String, Object> count() {
      return Map.of("count", 1);
    }

    @PostMapping("actions/greet")
    @AtAction(value = "greet", label = "Greet", order = 2, prompt = "Greet?")
    void greet(@ActionId long id, @ActionInput CustomerNote note, ActionRun run) {
      calls.add(List.of(id, note.text(), run.input()));
    }

    @PostMapping("/actions/check")
    @AtAction(value = "check", label = "Check", fields = {"level", "stays"})
    void check(ActionRow customer) {
      calls.add(List.of(customer.id(), customer.string("level"), customer.integer("stays")));
      assertThatThrownBy(() -> customer.get("name")).hasMessageContaining("\"name\"");
    }

    @PostMapping("/actions/mail")
    @AtAction(value = "mail", label = "Mail")
    void mail(@ActionId List<Long> ids) {
      calls.add(ids);
    }

    @PostMapping("/actions/tag")
    @AtAction(value = "tag", label = "Tag")
    void tag(@ActionId List<Map<String, Object>> ids, List<ActionRow> rows) {
      calls.add(List.of(ids, rows.size()));
    }

    @PostMapping("/actions/upgrade")
    @AtAction(value = "upgrade", label = "Upgrade", fields = "level")
    void upgrade(@ActionId int id) {
      calls.add(id);
    }

    @AtRefusal({"upgrade", "map"})
    String upgraded(ActionRow customer) {
      return "Not " + customer.id();
    }

    @PostMapping("/actions/run")
    @AtAction(value = "run", label = "Run", queryTarget = true)
    Object run(ActionTarget customers) {
      for (List<ActionRow> batch : customers.batches()) {
        calls.add(batch.size());
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Closed");
      }
      return customers.summary();
    }

    @PostMapping("/actions/secret")
    @AtAction(value = "secret", label = "Secret")
    void secret() {
      calls.add("secret");
    }
  }

  /** Served at a path others cannot refer to. */
  @RestController
  @RequestMapping("/api/cities/{city}/customers")
  static class CityController extends AtReadOnlyTableController<Customer> {
    CityController(Database database) {
      super(Customer.TYPE, database);
    }
  }

  /** Its methods are called through a proxy. */
  @RestController
  @RequestMapping("/api/vault")
  static class VaultController extends AtReadOnlyTableController<Customer> {
    final List<Object> calls = new ArrayList<>();

    VaultController(Database database) {
      super(Customer.TYPE, database);
    }

    @Transactional
    @PostMapping("/actions/run")
    @AtAction(value = "run", label = "Run")
    public Object run(ActionTarget customers) {
      for (List<ActionRow> batch : customers.batches()) {
        calls.add(batch.size());
        throw new ResponseStatusException(HttpStatus.CONFLICT, "Closed");
      }
      return customers.summary();
    }
  }

  @TestConfiguration
  static class Beans {
    @Bean
    PlatformTransactionManager transactions() {
      return new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
          return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {}

        @Override
        public void rollback(TransactionStatus status) {}
      };
    }

    @Bean
    VaultController vault(Database database) {
      return new VaultController(database);
    }

    @Bean
    CityController city(Database database) {
      return new CityController(database);
    }

    @Bean
    OneCustomer database() {
      return new OneCustomer();
    }

    @Bean
    DeskController desk(Database database) {
      return new DeskController(database);
    }
  }

  @Autowired MockMvcTester mvc;
  @Autowired OneCustomer database;
  @Autowired DeskController desk;
  @Autowired VaultController vault;

  @BeforeEach
  void forget() {
    database.statements.clear();
    desk.calls.clear();
  }

  private MvcTestResult get(String uri) {
    return mvc.get().uri("/api/desk/" + uri).exchange();
  }

  private MvcTestResult run(String action, String body) {
    return mvc.post()
        .uri("/api/desk/actions/" + action)
        .contentType("application/json")
        .content(body)
        .exchange();
  }

  @Test
  void tellsClientsWhatThereIs() {
    assertThat(get("meta"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.actions")
        .asArray()
        .contains(
            Map.of(
                "name", "count", "label", "Count", "level", "table", "processor", "backend", "value",
                "/api/desk/actions/count"),
            Map.of(
                "name", "greet", "label", "Greet", "level", "row", "processor", "backend", "value",
                "/api/desk/actions/greet", "order", 2, "promptText", "Greet?", "inputForm",
                "CustomerNote"),
            Map.of(
                "name", "run", "label", "Run", "level", "rows", "processor", "backend", "value",
                "/api/desk/actions/run", "queryTarget", Map.of("maxRows", 10_000)),
            Map.of(
                "name", "print", "label", "Print", "level", "table", "processor", "backend", "value",
                "/print"),
            Map.of(
                "name", "map", "label", "Map", "level", "row", "processor", "custom", "value",
                "map"))
        .hasSize(9);
    assertThat(get("meta/form/CustomerNote"))
        .hasStatusOk()
        .hasHeader("Cache-Control", "no-cache, private")
        .bodyText()
        .contains("Say a little more");
    assertThat(get("meta/form/Nope")).hasStatus(404);
  }

  @Test
  void tellsNoPathThatHasVariables() {
    assertThat(mvc.get().uri("/api/cities/york/customers/meta").exchange())
        .hasStatusOk()
        .bodyText()
        .doesNotContain("db.http.path\":\"/api/cities");
    assertThat(get("meta")).bodyText().contains("db.http.path\":\"/api/desk\"");
  }

  @Test
  void tellsForEachRow() {
    assertThat(get("query?$select=id&$actions=true"))
        .hasStatusOk()
        .bodyText()
        .isEqualTo(
            "[{\"id\":7,\"$actions\":[\"greet\",\"check\",\"mail\",\"tag\",\"run\"],"
                + "\"$disabledReasons\":{\"upgrade\":\"Not {id=7}\",\"map\":\"Not {id=7}\"},"
                + "\"$can\":5}]");
    assertThat(get("meta/actions/7"))
        .hasStatusOk()
        .hasHeader("Cache-Control", "no-store, private")
        .bodyJson()
        .extractingPath("$.disabledReasons.map")
        .isEqualTo("Not {id=7}");
  }

  @Test
  void givesTheMethodWhatItAsksFor() {
    assertThat(mvc.post().uri("/api/desk/actions/count").exchange())
        .hasStatusOk()
        .bodyText()
        .isEqualTo("{\"count\":1}");
    assertThat(run("greet", "{\"ids\":{\"id\":7},\"input\":{\"text\":\"Hello\"}}"))
        .hasStatusOk()
        .bodyText()
        .isEmpty();
    assertThat(run("check", "{\"ids\":{\"id\":7}}")).hasStatusOk();
    assertThat(run("mail", "{\"ids\":[{\"id\":7},{\"id\":8}]}")).hasStatusOk();
    assertThat(desk.calls)
        .containsExactly(
            List.of(7L, "Hello", Map.of("text", "Hello")),
            List.of(Map.of("id", 7L), "gold", 3L),
            List.of(7L, 8L));
    // (only the one that reads the row asks for it)
    assertThat(database.statements).hasSize(1);
  }

  @Test
  void findsTheIdOfAnotherKey() {
    assertThat(run("mail", "{\"ids\":[{\"email\":\"ann@example.com\"}]}")).hasStatusOk();
    assertThat(run("tag", "{\"ids\":[{\"email\":\"ann@example.com\"}]}")).hasStatusOk();
    assertThat(desk.calls)
        .containsExactly(List.of(7L), List.of(List.of(Map.of("id", 7L)), 1));
  }

  @Test
  void refuses() {
    assertThat(run("upgrade", "{\"ids\":{\"id\":7}}"))
        .hasStatus(409)
        .bodyJson()
        .extractingPath("$.reason")
        .isEqualTo("Not {id=7}");
    assertThat(run("tag", "{\"ids\":[{\"id\":7},{\"id\":8}]}"))
        .hasStatus(409)
        .bodyJson()
        .extractingPath("$.ids")
        .asArray()
        .containsExactly(Map.of("id", 8));
    assertThat(run("greet", "{\"ids\":{\"id\":7},\"input\":{\"text\":\"x\"}}"))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.errors[0].path")
        .isEqualTo("text");
    for (String body : List.of("{", "[]", "{}", "{\"ids\":7}", "{\"ids\":{\"id\":\"7\"}}")) {
      assertThat(run("greet", body)).hasStatus(400);
    }
    assertThat(run("secret", ""))
        .hasStatus(403)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("ACTION_FORBIDDEN");
    assertThat(
            mvc.post()
                .uri("/api/desk/actions/mail")
                .contentType("text/plain")
                .content("{\"ids\":[{\"id\":7}]}")
                .exchange())
        .hasStatus(415);
    assertThat(desk.calls).isEmpty();
  }

  @Test
  void answersWithoutTheMethodOrInItsPlace() {
    assertThat(run("run", "{\"query\":{\"q\":\"level=gold\",\"dryRun\":true}}"))
        .hasStatusOk()
        .bodyText()
        .isEqualTo("{\"matched\":1}");
    assertThat(desk.calls).isEmpty();
    // (it stopped at a row: the client is told how far it came)
    assertThat(run("run", "{\"ids\":[{\"id\":7}]}"))
        .hasStatusOk()
        .bodyJson()
        .isEqualTo(
            "{\"matched\":1,\"processed\":0,\"skipped\":[],\"failed\":[{\"id\":{\"id\":7},"
                + "\"reason\":\"Closed\",\"status\":409}],"
                + "\"aborted\":{\"status\":409,\"message\":\"Closed\"}}");
    assertThat(run("run", "{\"ids\":[{\"id\":8}]}"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.skipped")
        .asArray()
        .containsExactly(Map.of("id", Map.of("id", 8)));
  }

  @Test
  void answersAFailedTransactionWithItsError() {
    assertThat(AopUtils.isCglibProxy(vault)).isTrue();
    // (nothing it did is left, so there is nothing to tell)
    assertThat(
            mvc.post()
                .uri("/api/vault/actions/run")
                .contentType("application/json")
                .content("{\"ids\":[{\"id\":7}]}")
                .exchange())
        .hasStatus(409);
  }

  // ── Declarations that make no sense stop the app ──────────────────────────

  static class NoPath extends AtReadOnlyTableController<Customer> {
    NoPath() {
      super(Customer.TYPE, new OneCustomer());
    }

    @AtAction(value = "a", label = "A")
    void a() {}
  }

  static class OneAndMany extends AtReadOnlyTableController<Customer> {
    OneAndMany() {
      super(Customer.TYPE, new OneCustomer());
    }

    @PostMapping("/a")
    @AtAction(value = "a", label = "A")
    void a(@ActionId long id, List<ActionRow> rows) {}
  }

  static class OwnBody extends AtReadOnlyTableController<Customer> {
    OwnBody() {
      super(Customer.TYPE, new OneCustomer());
    }

    @PostMapping("/a")
    @AtAction(value = "a", label = "A")
    void a(@RequestBody String body) {}
  }

  static class NoSuchField extends AtReadOnlyTableController<Customer> {
    NoSuchField() {
      super(Customer.TYPE, new OneCustomer());
    }

    @PostMapping("/a")
    @AtAction(value = "a", label = "A", fields = "nope")
    void a(ActionRow row) {}
  }

  static class SealedField extends AtReadOnlyTableController<Customer> {
    SealedField() {
      super(Customer.TYPE, new OneCustomer());
    }

    @PostMapping("/a")
    @AtAction(value = "a", label = "A", fields = "note")
    void a(ActionRow row) {}
  }

  static class NobodysRefusal extends AtReadOnlyTableController<Customer> {
    NobodysRefusal() {
      super(Customer.TYPE, new OneCustomer());
    }

    @AtRefusal("b")
    String no(ActionRow row) {
      return null;
    }
  }

  @Test
  void refusesWrongDeclarations() {
    assertThatThrownBy(NoPath::new).hasMessageContaining("needs a @PostMapping");
    assertThatThrownBy(OneAndMany::new).hasMessageContaining("one row or several");
    assertThatThrownBy(OwnBody::new).hasMessageContaining("no @RequestBody");
    assertThatThrownBy(NoSuchField::new).hasMessageContaining("no stored field");
    assertThatThrownBy(SealedField::new).hasMessageContaining("@db.writeOnly");
    assertThatThrownBy(NobodysRefusal::new).hasMessageContaining("does not have: b");
  }
}
