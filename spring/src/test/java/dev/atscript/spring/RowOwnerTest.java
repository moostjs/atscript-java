package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionTarget;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

/**
 * Controllers of tables whose rows belong to owners: each request works on the rows of the one that
 * {@code rowOwner()} names. What the tables answer then is compared in {@code OwnersTest} of the
 * library for databases.
 */
@SpringBootTest(
    properties = "spring.main.banner-mode=off",
    webEnvironment = WebEnvironment.RANDOM_PORT)
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class RowOwnerTest {
  private static final Path DIR = Path.of("../conformance/golden/owners");
  private static final AtGraph GRAPH = AtGraph.parse(read());

  record Any(Map<String, Object> toMap) implements AtModel {}

  private static String read() {
    try {
      return Files.readString(DIR.resolve("graph.json"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static AtType<Any> type(String name) {
    return new AtType<>(Any.class, GRAPH.type("owned.as", name), row -> new Any(object(row)));
  }

  /** How often an owner was asked for. */
  private static final AtomicInteger ASKED = new AtomicInteger();

  /** The tenant of a request, who is not known without the header. */
  private static String tenant() {
    ASKED.incrementAndGet();
    String tenant =
        ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
            .getRequest()
            .getHeader("X-Tenant");
    if (tenant == null) {
      throw new ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
    }
    return tenant;
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    Invoices.class, Customers.class, Open.class, RowsOfInvoices.class, Operator.class, Loose.class,
    Amounts.class, Tenants.class, BareTenants.class, Books.class, Presets.class, Inherited.class
  })
  static class App {
    @Bean
    DataSource tables() throws IOException {
      Path file = Files.createTempFile("owners", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }
  }

  @RestController
  @RequestMapping("/invoices")
  static class Invoices extends AtTableController<Any> {
    private final Rows<Any> mine;

    Invoices(Database database) {
      super(type("Invoice"), database);
      this.mine = Rows.of(type("Invoice"), database());
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }

    @AtAction(value = "pay", label = "Pay", fields = "state")
    @PostMapping("/actions/pay")
    void pay(@ActionId String id) {
      mine.update(Map.of("id", id, "state", "paid"));
    }

    @AtAction(value = "mark", label = "Mark", queryTarget = true, maxRows = 50)
    @PostMapping("/actions/mark")
    Map<String, Object> mark(@ActionId List<String> ids) {
      ids.forEach(id -> mine.update(Map.of("id", id, "state", "marked")));
      return Map.of("marked", ids);
    }

    @AtAction(value = "see", label = "See", fields = "tenantId")
    @PostMapping("/actions/see")
    Map<String, Object> see(ActionRow row) {
      return Map.of("tenant", row.get("tenantId"));
    }

    @AtAction(value = "sweep", label = "Sweep", queryTarget = true, maxRows = 50, batchSize = 1)
    @PostMapping("/actions/sweep")
    Map<String, Object> sweep(ActionTarget target) {
      for (List<ActionRow> batch : target.batches()) {
        batch.forEach(row -> mine.update(Map.of("id", row.id().get("id"), "state", "swept")));
      }
      return target.summary();
    }
  }

  @RestController
  @RequestMapping("/customers")
  static class Customers extends AtTableController<Any> {
    Customers(Database database) {
      super(type("Customer"), database);
    }

    /** (by the name of its field, as an owner of several has to be) */
    @Override
    protected Object rowOwner() {
      String tenant = tenant();
      return Map.of(tenant.equals("x") ? "customerId" : "tenantId", tenant);
    }
  }

  @RestController
  @RequestMapping("/open")
  @AtActionsFrom(value = Invoices.class, actions = {"pay", "mark"})
  static class Open extends AtReadOnlyTableController<Any> {
    Open(Database database) {
      super(type("Open"), database);
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }
  }

  @RestController
  @RequestMapping("/rows")
  static class RowsOfInvoices extends AtTableController<Any> {
    RowsOfInvoices(Database database) {
      super(type("Rows"), database);
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }
  }

  @RestController
  @RequestMapping("/ops/invoices")
  static class Operator extends AtTableController<Any> {
    Operator(Database database) {
      super(type("Invoice"), database);
    }

    @Override
    protected Object rowOwner() {
      return ALL_OWNERS;
    }
  }

  @RestController
  @RequestMapping("/ops/loose")
  static class Loose extends AtReadOnlyTableController<Any> {
    Loose(Database database) {
      super(type("Loose"), database);
    }

    @Override
    protected Object rowOwner() {
      return ALL_OWNERS;
    }
  }

  @RestController
  @RequestMapping("/amounts")
  static class Amounts extends AtReadOnlyTableController<Any> {
    Amounts(Database database) {
      super(type("Amounts"), database);
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }
  }

  @RestController
  @RequestMapping("/tenants")
  static class Tenants extends AtTableController<Any> {
    Tenants(Database database) {
      super(type("Tenant"), database);
    }

    @Override
    protected Object rowOwner() {
      return Map.of("tenantId", tenant());
    }
  }

  @RestController
  @RequestMapping("/bare-tenants")
  static class BareTenants extends AtReadOnlyTableController<Any> {
    BareTenants(Database database) {
      super(type("Tenant"), database);
    }
  }

  @RestController
  @RequestMapping("/books")
  static class Books extends AtReadOnlyTableController<Any> {
    Books(Database database) {
      super(type("Book"), database);
    }

    @Override
    protected Object rowOwner() {
      return Map.of("tenantId", tenant(), "bookId", 1);
    }
  }

  @RestController
  @RequestMapping("/presets")
  static class Presets extends AtPresetsController<Any> {
    Presets(Database database) {
      super(type("OwnedPreset"), database);
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }

    @Override
    protected String currentUser() {
      return "ann";
    }
  }

  /** As an editor writes a method that overrides another one. */
  @RestController
  @RequestMapping("/inherited")
  static class Inherited extends AtTableController<Any> {
    Inherited(Database database) {
      super(type("Invoice"), database);
    }

    @Override
    protected Object rowOwner() {
      return super.rowOwner();
    }
  }

  @Autowired private Database database;
  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    ASKED.set(0);
  }

  private record Answer(int status, String text) {
    Object body() {
      return AtJson.parse(text);
    }

    Object at(String field) {
      return object(body()).get(field);
    }
  }

  private Answer ask(String tenant, String method, String at, Object body) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + at))
            .method(
                method,
                body == null
                    ? BodyPublishers.noBody()
                    : BodyPublishers.ofString(AtJson.write(body)));
    if (tenant != null) {
      request.header("X-Tenant", tenant);
    }
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    HttpResponse<String> response = client.send(request.build(), BodyHandlers.ofString());
    return new Answer(response.statusCode(), response.body());
  }

  private Answer get(String tenant, String at) throws Exception {
    return ask(tenant, "GET", at, null);
  }

  private static List<String> ids(Object rows) {
    List<String> out = new ArrayList<>();
    ((List<?>) rows).forEach(row -> out.add((String) object(row).get("id")));
    return out.stream().sorted().toList();
  }

  private Map<String, Object> stored(String id) {
    return Rows.of(type("Invoice"), database.ofAll())
        .first(Map.of("id", id))
        .orElseThrow()
        .toMap();
  }

  /** The rows of {@code b}. */
  private String theirs() {
    StringBuilder out = new StringBuilder();
    for (String name : List.of("Invoice", "Customer", "Line")) {
      Rows.of(type(name), database.of(Map.of("tenantId", "b")))
          .find(Map.of())
          .forEach(row -> out.append(row.toMap()).append('\n'));
    }
    return out.toString();
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  @Test
  void everyReadIsOfTheRowsOfTheRequest() throws Exception {
    assertThat(ids(get("a", "/invoices/query").body()))
        .containsExactly("ia0", "ia1", "ia2", "ia3", "ia4");
    assertThat(ids(get("b", "/invoices/query").body()))
        .containsExactly("ib0", "ib1", "ib2", "ib3", "ib4");
    assertThat(object(get("a", "/invoices/pages?$size=2").body())).containsEntry("count", 5L);
    assertThat(get("a", "/invoices/query?$count").body()).isEqualTo(5L);
    assertThat(get("a", "/invoices/query?tenantId=b").body()).isEqualTo(List.of());
    assertThat(ids(get("b", "/books/query").body())).allMatch(id -> id.startsWith("kb"));
    assertThat(ids(get("a", "/customers/query").body())).isNotEmpty().allMatch(id -> id.startsWith("ca"));
    Answer misnamed = get("x", "/customers/query");
    assertThat(misnamed.status()).isEqualTo(500);
    assertThat(misnamed.at("code")).isEqualTo("OWNER_INVALID");
    assertThat(ASKED.get()).as("asked once for each request").isEqualTo(8);
  }

  @Test
  void aRowOfSomebodyElseIsAMissingOne() throws Exception {
    for (String at :
        List.of("/invoices/one/ID", "/invoices/meta/actions/ID", "/invoices/one?id=ID")) {
      Answer theirs = get("a", at.replace("ID", "ib1"));
      assertThat(theirs).isEqualTo(get("a", at.replace("ID", "nope")));
    }
  }

  @Test
  void itSaysWhoseItIsOrIsRefused() throws Exception {
    assertThat(get(null, "/invoices/query").status()).isEqualTo(401);
    Answer empty = get("", "/invoices/query");
    assertThat(empty.status()).isEqualTo(500);
    assertThat(empty.at("message")).isEqualTo("The owner of the data is not valid");
    assertThat(empty.text()).doesNotContain("tenantId");
    assertThat(get("", "/invoices/meta").status()).isEqualTo(500);
    assertThat(get("a", "/amounts/query").at("message"))
        .isEqualTo("The owner of the data is not known");
  }

  @Test
  void aTableWithoutAnOwnerSaysWhoseItsRelatedRowsAre() throws Exception {
    List<?> tenants = (List<?>) get("a", "/tenants/query?$with=invoices&$sort=id").body();
    assertThat(ids(object(tenants.get(0)).get("invoices"))).hasSize(5);
    assertThat(ids(object(tenants.get(1)).get("invoices"))).isEmpty();
    assertThat((List<?>) get(null, "/bare-tenants/query").body()).hasSize(2);
    Answer refused = get(null, "/bare-tenants/query?$with=invoices");
    assertThat(refused.status()).isEqualTo(500);
    assertThat(refused.at("message")).isEqualTo("The owner of the data is not known");
  }

  @Test
  void allRowsAreThereOnPurpose() throws Exception {
    assertThat(get(null, "/ops/invoices/query?$count").body()).isEqualTo(10L);
    assertThat(get(null, "/ops/loose/query?$count").body()).isEqualTo(10L);
    assertThat(
            ask(null, "PATCH", "/ops/invoices", Map.of("id", "ib1", "amount", 3)).status())
        .isEqualTo(200);
  }

  @Test
  void metaSaysThatTheServerFillsTheOwnerIn() throws Exception {
    assertThat(tenantIn(get("a", "/invoices/meta"))).containsEntry("readOnly", true);
    assertThat(tenantIn(get("b", "/invoices/meta"))).containsEntry("readOnly", true);
    assertThat(tenantIn(get(null, "/ops/invoices/meta"))).doesNotContainKey("readOnly");
  }

  private static Map<String, Object> tenantIn(Answer meta) {
    return object(object(meta.at("fields")).get("tenantId"));
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Test
  void writesAreOfTheRowsOfTheRequest() throws Exception {
    String before = theirs();
    Map<String, Object> row = Map.of("id", "in", "number", 9, "state", "new", "amount", 1);
    assertThat(ask("a", "POST", "/invoices", row).status()).isEqualTo(201);
    assertThat(stored("in")).containsEntry("tenantId", "a");
    Answer other =
        ask(
            "a", "POST", "/invoices",
            Map.of("id", "io", "number", 8, "state", "new", "amount", 1, "tenantId", "b"));
    assertThat(other.status()).isEqualTo(400);
    assertThat(object(((List<?>) other.at("errors")).get(0)))
        .containsEntry("path", "tenantId")
        .containsEntry("code", "OWNER_MISMATCH");
    for (String id : List.of("ib1", "nope")) {
      assertThat(ask("a", "PATCH", "/invoices", Map.of("id", id, "amount", 1)).at("matchedCount"))
          .isEqualTo(0L);
      assertThat(ask("a", "PATCH", "/rows", Map.of("id", id, "amount", 1)).at("matchedCount"))
          .isEqualTo(0L);
      assertThat(ask("a", "DELETE", "/invoices/" + id, null).status()).isEqualTo(404);
      assertThat(ask("a", "DELETE", "/rows/" + id, null).status()).isEqualTo(404);
    }
    assertThat(ask("a", "PATCH", "/rows", Map.of("id", "ia1", "amount", 7)).status())
        .isEqualTo(200);
    assertThat(stored("ia1")).containsEntry("amount", 7L);
    assertThat(theirs()).isEqualTo(before);
  }

  // ── Actions ───────────────────────────────────────────────────────────────

  @Test
  void actionsGetTheRowsOfTheRequest() throws Exception {
    String before = theirs();
    assertThat(run("/invoices/actions/pay", Map.of("ids", Map.of("id", "ia1"))).status())
        .isEqualTo(200);
    assertThat(stored("ia1")).containsEntry("state", "paid");
    assertThat(ASKED.get()).as("the action itself asks no more").isEqualTo(1);
    for (String action : List.of("pay", "see")) {
      assertThat(run("/invoices/actions/" + action, Map.of("ids", Map.of("id", "ib1"))))
          .isEqualTo(run("/invoices/actions/" + action, Map.of("ids", Map.of("id", "nope"))));
    }
    assertThat(run("/invoices/actions/see", Map.of("ids", Map.of("id", "ia1"))).at("tenant"))
        .isEqualTo("a");
    Answer some =
        run("/invoices/actions/mark", Map.of("ids", List.of(Map.of("id", "ia1"), Map.of("id", "ib1"))));
    assertThat(some.status()).isEqualTo(409);
    assertThat((List<?>) run("/invoices/actions/mark", Map.of("query", Map.of("q", ""))).at("marked"))
        .hasSize(5);
    assertThat(object(run("/invoices/actions/sweep", Map.of("query", Map.of("q", "state=marked"))).body()))
        .containsEntry("matched", 5L)
        .containsEntry("processed", 5L);
    assertThat(theirs()).isEqualTo(before);
  }

  @Test
  void aViewOffersActionsForTheRowsOfTheRequest() throws Exception {
    Rows<Any> all = Rows.of(type("Invoice"), database.ofAll());
    all.updateMany(Map.of(), Map.of("state", "open"));
    String before = theirs();
    List<?> listed = (List<?>) get("a", "/open/query?$actions=true").body();
    assertThat(ids(listed)).hasSize(5);
    assertThat(list(object(listed.get(0)).get("$actions")))
        .containsExactlyInAnyOrder("pay", "mark");
    Answer run = run("/open/delegated-actions/mark", Map.of("query", Map.of("q", "")));
    assertThat(object(run.body())).containsEntry("matched", 5L).containsEntry("processed", 5L);
    assertThat(theirs()).isEqualTo(before);
  }

  private Answer run(String at, Object body) throws Exception {
    return ask("a", "POST", at, body);
  }

  @Test
  void presetsAreThoseOfTheOwner() throws Exception {
    Map<String, Object> row =
        Map.of("type", "preset", "app", "a", "tableKey", "t", "data", Map.of("label", "Mine"));
    String list = "/presets/query?app=a&tableKey=t";
    Answer made = ask("a", "POST", "/presets", row);
    assertThat(made.status()).as(made.text()).isEqualTo(201);
    String id = (String) made.at("insertedId");
    assertThat(ids(get("a", list).body())).containsExactly(id);
    assertThat(ids(get("b", list).body())).isEmpty();
    Map<String, Object> patch = Map.of("id", id, "data", Map.of("label", "Ours"));
    assertThat(ask("b", "PATCH", "/presets", patch).status()).isNotEqualTo(500);
    assertThat(ask("b", "DELETE", "/presets/" + id, null).status()).isEqualTo(404);
    assertThat(get("a", list).text()).contains("Mine");
    assertThat(ask("a", "PATCH", "/presets", patch).status()).isEqualTo(200);
    assertThat(get("a", list).text()).contains("Ours");
    assertThat(ask("a", "DELETE", "/presets/" + id, null).status()).isEqualTo(200);
    assertThat(ids(get("a", list).body())).isEmpty();
  }

  // ── Without an owner ──────────────────────────────────────────────────────

  @Test
  void theMethodOfTheLibraryNamesNobody() throws Exception {
    Answer refused = get("a", "/inherited/query");
    assertThat(refused.status()).isEqualTo(500);
    assertThat(refused.at("code")).isEqualTo("OWNER_INVALID");
  }

  static class Forgotten extends AtTableController<Any> {
    Forgotten(String type, Database database) {
      super(type(type), database);
    }
  }

  @Test
  void theAppDoesNotStartWithoutOne() {
    assertThatThrownBy(() -> new Forgotten("Invoice", database))
        .hasMessageContaining(
            "Forgotten: the rows of \"invoices\" belong to owners (@db.table.ownedBy tenantId)."
                + " Override rowOwner()");
    assertThatThrownBy(() -> new Forgotten("Rows", database))
        .hasMessageContaining("Override rowOwner()");
    assertThat(new Forgotten("Tenant", database)).isNotNull();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object raw) {
    return (List<Object>) raw;
  }
}
