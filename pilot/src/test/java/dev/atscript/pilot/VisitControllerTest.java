package dev.atscript.pilot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.db.AtColumn;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.Sql;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/** A view that is read, and written through to its table. */
class VisitControllerTest {
  private static final Map<String, Object> ROW =
      Map.of(
          "id", 7L, "customerId", 3L, "room", "quiet", "from", 1000L, "hours", 2L,
          "customerName", "Ann");

  private final List<Sql> statements = new ArrayList<>();
  private MockMvcTester mvc;

  @BeforeEach
  void serve() {
    Database database =
        new Database() {
          @Override
          public List<Object[]> select(Sql sql, List<AtColumn> columns) {
            statements.add(sql);
            return List.<Object[]>of(columns.stream().map(c -> ROW.get(c.name())).toArray());
          }

          @Override
          public long count(Sql sql) {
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
        };
    mvc = MockMvcTester.of(new VisitController(database));
  }

  private MvcResult insert(String prefer) {
    return mvc.post()
        .uri("/api/visits")
        .contentType(MediaType.APPLICATION_JSON)
        .header("Prefer", prefer)
        .content(
            """
            {"customerId":3,"room":"quiet","from":1000,"hours":2,"customerName":"x","until":1}""")
        .exchange()
        .getMvcResult();
  }

  @Test
  void computesWhatTheDatabaseHasNot() {
    assertThat(mvc.get().uri("/api/visits/query?$select=customerName,until"))
        .bodyText()
        .isEqualTo("[{\"customerName\":\"Ann\",\"id\":7,\"until\":7201000}]");
    assertThat(statements.get(0).text())
        .isEqualTo(
            "SELECT \"customerName\", \"id\", \"from\", \"hours\" FROM \"visit_rows\" WHERE 1=1 LIMIT"
                + " ?");
  }

  @Test
  void writesToTheTableAndAnswersWithTheRowOfTheView() throws Exception {
    MvcResult stored = insert("return=representation");
    assertEquals(
        "return=representation", stored.getResponse().getHeader("Preference-Applied"));
    assertEquals(
        "{\"insertedId\":7,\"row\":{\"id\":7,\"customerId\":3,\"room\":\"quiet\",\"from\":1000,"
            + "\"hours\":2,\"customerName\":\"Ann\",\"until\":7201000}}",
        stored.getResponse().getContentAsString());
    assertThat(statements.get(0).text())
        .startsWith(
            "INSERT INTO \"visits\" (\"customerId\", \"room\", \"from\", \"hours\") VALUES");
    MvcResult plain = insert("return=minimal, handling=lenient");
    assertEquals("{\"insertedId\":7}", plain.getResponse().getContentAsString());
    assertEquals(null, plain.getResponse().getHeader("Preference-Applied"));
  }
}
