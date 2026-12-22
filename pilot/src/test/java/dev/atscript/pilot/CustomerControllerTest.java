package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Sql;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import dev.atscript.pilot.models.Customer;
import dev.atscript.spring.AtTableController;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** What the controller adds to the reader: status, headers, paths, and the rules of a request. */
@SpringBootTest
@AutoConfigureMockMvc
class CustomerControllerTest {
  private static final Map<String, Object> ROW =
      Map.of(
          "id", 7L, "name", "Ann", "email", "ann@example.com", "level", "gold", "newsletter", true,
          "address__city", "Utrecht", "address__country", "NL", "stays", 3L, "spent", "10.50");

  /** One customer, and the statements that asked for it. */
  static final class OneCustomer implements Database {
    final List<Sql> statements = new ArrayList<>();

    @Override
    public List<Object[]> select(Sql sql, List<AtColumn> columns) {
      statements.add(sql);
      return List.<Object[]>of(columns.stream().map(column -> ROW.get(column.name())).toArray());
    }

    @Override
    public long count(Sql sql) {
      statements.add(sql);
      return 1;
    }

    @Override
    public long update(Sql sql) {
      statements.add(sql);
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
  }

  /** The same table for someone who may see the Dutch customers, without their email and city. */
  @RestController
  @RequestMapping("/api/dutch")
  static class DutchController extends AtTableController<Customer> {
    DutchController(Database database) {
      super(Customer.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return new ReadRules() {
        @Override
        public boolean visible(String path) {
          return !path.equals("email") && !path.equals("address.city");
        }

        @Override
        public Map<String, Object> scope() {
          return Map.of("address.country", "NL");
        }
      };
    }

    @Override
    protected WriteRules writeRules() {
      return new WriteRules() {
        @Override
        public void allow(WriteAction action) {
          if (action == WriteAction.REPLACE) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
          }
        }

        @Override
        public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
          row.put("newsletter", false);
          return row;
        }

        @Override
        public Check check() {
          return written -> {
            if (written.matching(scopeOf()) != written.rows().size()) {
              throw new ResponseStatusException(HttpStatus.FORBIDDEN);
            }
          };
        }

        private Map<String, Object> scopeOf() {
          return rules().scope();
        }
      };
    }
  }

  @TestConfiguration
  static class Beans {
    @Bean
    OneCustomer database() {
      return new OneCustomer();
    }

    @Bean
    DutchController dutch(Database database) {
      return new DutchController(database);
    }
  }

  @Autowired MockMvcTester mvc;
  @Autowired OneCustomer database;

  @BeforeEach
  void forget() {
    database.statements.clear();
  }

  private MvcTestResult get(String uri) {
    return mvc.get().uri(java.net.URI.create(uri)).exchange();
  }

  @Test
  void servesTheMetadataOnceToAClientThatKeepsIt() {
    MvcTestResult first = get("/api/customers/meta");
    assertThat(first)
        .hasStatusOk()
        .hasHeader("Cache-Control", "no-cache, private")
        .bodyJson()
        .hasPathSatisfying("$.fields.name.filterable", it -> assertThat(it).isEqualTo(true))
        .hasPathSatisfying(
            "$.type.metadata['db.http.path']", it -> assertThat(it).isEqualTo("/api/customers"));
    String etag = first.getResponse().getHeader("ETag");
    assertThat(
            mvc.get().uri("/api/customers/meta").header("If-None-Match", etag).exchange())
        .hasStatus(304);
  }

  @Test
  void tellsWhereARelatedTableIs() {
    // (the Dutch customers are served too: the primary controller counts)
    assertThat(get("/api/visits/meta"))
        .hasStatusOk()
        .bodyJson()
        .extractingPath("$.type.type.props.customerId.ref.type.metadata['db.http.path']")
        .isEqualTo("/api/customers");
  }

  @Test
  void readsRows() {
    assertThat(get("/api/customers/query?name~='/%5Ea/i'&$sort=-stays&$select=name,address.city"))
        .hasStatusOk()
        .bodyText()
        .isEqualTo("[{\"name\":\"Ann\",\"address\":{\"city\":\"Utrecht\"},\"id\":7}]");
    assertThat(get("/api/customers/query?$count")).hasContentType("text/plain").bodyText().isEqualTo("1");
    assertThat(get("/api/customers/one/ann%40example.com")).hasStatusOk();
    assertThat(database.statements.get(2).params()).containsExactly("ann@example.com", 1L);
  }

  @Test
  void neverReadsTheNote() {
    assertThat(get("/api/customers/one/7")).hasStatusOk().bodyText().doesNotContain("note");
    assertThat(get("/api/customers/query?note=x"))
        .hasStatus(400)
        .bodyJson()
        .extractingPath("$.code")
        .isEqualTo("FIELD_WRITE_ONLY");
  }

  @Test
  void hidesFieldsAndRows() {
    for (String uri : List.of("query", "query?$select=-id", "query?$select=note", "query?$select=address", "one/7")) {
      assertThat(get("/api/dutch/" + uri)).hasStatusOk().bodyText().doesNotContain("ann@", "Utrecht");
      Sql sql = database.statements.get(database.statements.size() - 1);
      assertThat(sql.text()).contains("\"address__country\" = ?").doesNotContain("email", "city", "note");
      assertThat(sql.params()).contains("NL");
    }
    for (String uri : List.of("query?email=x", "query?$sort=address.city", "query?$select=email", "query?nope=1")) {
      assertThat(get("/api/dutch/" + uri))
          .hasStatus(400)
          .bodyJson()
          .extractingPath("$.code")
          .isEqualTo("UNKNOWN_FIELD");
    }
    // (no key a hidden field is part of)
    assertThat(get("/api/dutch/one/ann%40example.com")).hasStatus(404);
    assertThat(get("/api/dutch/meta"))
        .hasStatusOk()
        .bodyText()
        .contains("country")
        .doesNotContain("\"email\":{", "\"city\"", "address.city");
  }

  private MvcTestResult send(HttpMethod method, String uri, String body) {
    return mvc.method(method)
        .uri(java.net.URI.create(uri))
        .contentType("application/json")
        .content(body)
        .exchange();
  }

  @Test
  void writesRows() {
    String row =
        "{\"name\":\"Bo\",\"email\":\"BO@example.com\",\"level\":\"gold\",\"newsletter\":true,"
            + "\"address\":{\"city\":\"Ghent\",\"country\":\"BE\"},\"stays\":1,\"spent\":\"0\"}";
    assertThat(send(HttpMethod.POST, "/api/customers", row))
        .hasStatus(201)
        .bodyText()
        .isEqualTo("{\"insertedId\":7}");
    assertThat(database.statements.get(0).params()).contains("bo@example.com", "Ghent");
    assertThat(send(HttpMethod.PATCH, "/api/customers", "{\"id\":7,\"stays\":{\"$inc\":1}}"))
        .hasStatusOk()
        .bodyText()
        .isEqualTo("{\"matchedCount\":1,\"modifiedCount\":1}");
    assertThat(send(HttpMethod.PUT, "/api/customers", row.replace("{\"name", "{\"id\":7,\"name")))
        .hasStatusOk();
    assertThat(mvc.delete().uri("/api/customers/7").exchange())
        .hasStatusOk()
        .bodyText()
        .isEqualTo("{\"deletedCount\":1}");
    assertThat(mvc.delete().uri("/api/customers?email=ann@example.com").exchange()).hasStatusOk();
  }

  @Test
  void refusesWhatIsNoRow() {
    for (String body : List.of("", "{", "7", "[7]", "{\"name\":7}", "{\"nope\":1}")) {
      assertThat(send(HttpMethod.POST, "/api/customers", body))
          .hasStatus(400)
          .bodyJson()
          .extractingPath("$.errors[0].message")
          .isNotNull();
    }
    assertThat(database.statements).isEmpty();
  }

  @Test
  void writesOnlyWhatItMaySee() {
    assertThat(send(HttpMethod.PATCH, "/api/dutch", "{\"id\":7,\"level\":\"gold\"}")).hasStatusOk();
    Sql update = database.statements.get(0);
    assertThat(update.text())
        .contains("\"newsletter\" = ?", "\"address__country\" = ?", "RETURNING \"id\"");
    assertThat(database.statements.get(1).params()).contains(7L, "NL");
    for (String hidden : List.of("\"email\":\"x@y.z\"", "\"address\":{\"city\":\"x\"}")) {
      assertThat(send(HttpMethod.PATCH, "/api/dutch", "{\"id\":7," + hidden + "}"))
          .hasStatus(400)
          .bodyJson()
          .extractingPath("$.code")
          .isEqualTo("UNKNOWN_FIELD");
    }
    assertThat(send(HttpMethod.PUT, "/api/dutch", "{\"id\":7}")).hasStatus(403);
    assertThat(mvc.delete().uri("/api/dutch/7").exchange()).hasStatusOk();
    assertThat(database.statements.get(2).text()).contains("\"address__country\" = ?");
  }

  @Test
  void answersAMissingRow() {
    assertThat(get("/api/customers/one/x%2Fy?$select=nope")).hasStatus(400);
    assertThat(get("/api/dutch/one/99999999999999999999"))
        .hasStatus(404)
        .bodyText()
        .isEqualTo(
            "{\"message\":\"Not found\",\"code\":\"NOT_FOUND\",\"statusCode\":404,"
                + "\"error\":\"Not Found\"}");
  }
}
