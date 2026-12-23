package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.AtJson;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.WriteAction;
import dev.atscript.pilot.models.Customer;
import dev.atscript.pilot.models.CustomerNote;
import dev.atscript.spring.AtListController;
import dev.atscript.spring.AtTableController;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The OpenAPI document springdoc makes of the app. (It asks nothing of the database.) */
@SpringBootTest
@AutoConfigureMockMvc
@Import({OpenApiTest.ListOfNotesController.class, OpenApiTest.GuardedController.class})
class OpenApiTest {
  private static final String COMPONENTS = "#/components/schemas/";

  @RestController
  @RequestMapping("/api/list")
  static class ListOfNotesController extends AtListController<CustomerNote> {
    ListOfNotesController() {
      super(CustomerNote.TYPE, List.of());
    }
  }

  /** What it allows depends on the user, and there is none while the document is made. */
  @RestController
  @RequestMapping("/api/guarded")
  static class GuardedController extends AtTableController<Customer> {
    GuardedController(Database database) {
      super(Customer.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      throw new IllegalStateException("Nobody is signed in");
    }

    @Override
    protected Set<WriteAction> writable() {
      throw new IllegalStateException("Nobody is signed in");
    }
  }

  @Autowired private MockMvcTester mvc;
  private Map<String, Object> document;

  @BeforeEach
  void read() {
    var out = mvc.get().uri("/v3/api-docs").exchange();
    assertThat(out).hasStatusOk();
    document =
        object(
            AtJson.parse(
                new String(out.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8)));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  /** What is at a path of names: {@code at("paths", "/api", "get")}; null for nothing. */
  private Object at(Object... names) {
    Object at = document;
    for (Object name : names) {
      at = at instanceof List<?> list ? list.get((Integer) name) : at == null ? null : object(at).get(name);
    }
    return at;
  }

  private Map<String, Object> schema(String name) {
    return object(at("components", "schemas", name));
  }

  private static Map<String, Object> ref(String name) {
    return Map.of("$ref", COMPONENTS + name);
  }

  private Object answer(String path, String method, String status) {
    return at("paths", path, method, "responses", status, "content", "application/json", "schema");
  }

  private Object body(String path, String method) {
    return at("paths", path, method, "requestBody", "content", "application/json", "schema");
  }

  private Set<String> parameters(String path) {
    Set<String> out = new HashSet<>();
    for (Object one : (List<?>) at("paths", path, "get", "parameters")) {
      out.add((String) object(one).get("name"));
    }
    return out;
  }

  @Test
  void describesTheEndpointsOfTables() {
    assertEquals("3.1.0", at("openapi"));
    assertEquals(
        Map.of("type", "array", "items", ref("Customer.Row")),
        answer("/api/customers/query", "get", "200"));
    assertEquals(ref("VisitRow.Row"), answer("/api/visits/one/{id}", "get", "200"));
    assertEquals(
        List.of(ref("Customer.Input"), Map.of("type", "array", "items", ref("Customer.Input"))),
        object(body("/api/customers", "post")).get("oneOf"));
    assertEquals(
        List.of(ref("Customer.Patch"), Map.of("type", "array", "items", ref("Customer.Patch"))),
        object(body("/api/customers", "patch")).get("oneOf"));
    assertEquals(ref("Atscript.Error"), answer("/api/customers/one", "get", "404"));
    // (writes of a view are for its table)
    assertEquals(ref("Visit.Input"), at("paths", "/api/visits", "put", "requestBody", "content",
        "application/json", "schema", "oneOf", 0));
    assertThat(parameters("/api/customers/query")).contains("$select", "$with", "$groupBy", "$search");
    assertThat(parameters("/api/visits/query")).contains("$select").doesNotContain("$search");
    assertThat(parameters("/api/customers/one")).contains("id", "$select");
  }

  /** The document is one for all: it tells what there is, not what one user may do. */
  @Test
  void asksForNoUser() {
    assertEquals(ref("Customer.Row"), answer("/api/guarded/one", "get", "200"));
    assertThat(object(at("paths", "/api/guarded"))).containsKeys("post", "put", "patch", "delete");
  }

  @Test
  void showsWhatClientsSeeAndSend() {
    Map<String, Object> row = object(schema("Customer.Row").get("properties"));
    assertThat(row).containsKeys("id", "address", "visits").doesNotContainKey("note");
    assertThat(schema("Customer.Row"))
        .doesNotContainKey("required")
        .containsEntry("title", "Customers: a row");
    assertThat(object(row.get("address"))).doesNotContainKey("required");
    assertThat(object(schema("Customer.Input").get("properties"))).containsKey("note");
    assertThat(schema("Customer.Input").get("required"))
        .isEqualTo(List.of("address", "email", "level", "name", "newsletter", "spent", "stays"));
    assertThat(object(at("components", "schemas", "Customer.Patch", "properties", "stays")))
        .containsEntry("anyOf", List.of(Map.of("type", "integer", "title", "Stays"), ref("Atscript.Change")));
  }

  /** Only what a table has, and each once. */
  @Test
  void leavesOutWhatThereIsNot() {
    Set<String> ids = new HashSet<>();
    for (var path : object(document.get("paths")).entrySet()) {
      assertThat(path.getKey()).doesNotEndWith("/").doesNotEndWith("/geo").doesNotContain("delegated");
      object(path.getValue())
          .forEach(
              (method, operation) -> {
                assertThat(ids.add((String) object(operation).get("operationId"))).isTrue();
                assertThat(object(operation)).doesNotContainKey("x-atscript");
              });
    }
    assertThat(ids).contains("customerQuery", "customerOne", "customerOneById", "visitInsert", "note");
  }

  @Test
  void describesActions() {
    Map<String, Object> note = object(body("/api/customers/actions/note", "post"));
    assertEquals(List.of("ids", "input"), note.get("required"));
    assertEquals(ref("CustomerNote"), object(note.get("properties")).get("input"));
    assertEquals(
        List.of("id"), object(object(note.get("properties")).get("ids")).get("required"));
    Map<String, Object> many = object(body("/api/customers/actions/unsubscribe", "post"));
    assertEquals("array", object(object(many.get("properties")).get("ids")).get("type"));
    assertThat(object(many.get("properties"))).containsKey("query");
    // (what the method takes of the action is no parameter of the request)
    assertThat((List<?>) at("paths", "/api/customers/actions/note", "post", "parameters"))
        .isNullOrEmpty();
  }

  /** An endpoint of the app itself that takes and returns models. */
  @Test
  void describesModels() {
    assertEquals(ref("Booking"), body("/api/bookings", "post"));
    assertEquals(
        ref("Booking"),
        at("paths", "/api/bookings", "post", "responses", "201", "content", "*/*", "schema"));
    Map<String, Object> fields = object(schema("Booking").get("properties"));
    assertEquals(12L, ((Number) object(fields.get("seats")).get("maximum")).longValue());
    assertEquals(List.of("quiet", "open", "meeting"), object(fields.get("room")).get("enum"));
    assertEquals(
        Map.of(
            "propertyName", "kind",
            "mapping",
                Map.of("card", COMPONENTS + "CardPayment", "invoice", COMPONENTS + "InvoicePayment")),
        object(fields.get("payment")).get("discriminator"));
  }

  @Test
  void describesLists() {
    assertEquals(
        Map.of("type", "array", "items", ref("CustomerNote")), answer("/api/list/query", "get", "200"));
    assertThat(parameters("/api/list/query")).contains("$sort", "$search").doesNotContain("$with", "$count");
    assertThat(object(at("paths"))).doesNotContainKey("/api/list/geo");
  }

  /** Every reference leads somewhere. */
  @Test
  void isComplete() {
    Map<String, Object> missing = new LinkedHashMap<>();
    look(document, missing);
    assertEquals(Map.of(), missing);
  }

  private void look(Object at, Map<String, Object> missing) {
    if (at instanceof Map<?, ?> map) {
      map.values().forEach(value -> look(value, missing));
    } else if (at instanceof List<?> list) {
      list.forEach(value -> look(value, missing));
    } else if (at instanceof String text
        && (text.startsWith("#/$defs/")
            || text.startsWith(COMPONENTS)
                && schema(text.substring(COMPONENTS.length())) == null)) {
      missing.put(text, "");
    }
  }
}
