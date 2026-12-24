package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.atscript.AtEnum;
import dev.atscript.AtGraph;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.ValidationException;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What an application may write in the maps of its rows and filters, besides JSON values. */
class JavaValuesTest {
  /** More digits than a {@code double} holds. */
  private static final BigDecimal LONG = new BigDecimal("12345678901234567.89");

  private static AtGraph graph;
  private Database database;

  private enum Channel implements AtEnum {
    WEB("web"),
    SHOP("shop");

    private final String value;

    Channel(String value) {
      this.value = value;
    }

    @Override
    public String value() {
      return value;
    }
  }

  private record Any(Map<String, Object> toMap) implements AtModel {}

  private static AtNode node(String file, String name) {
    return graph.type(file, name);
  }

  private static AtTable table(String file, String name) {
    return AtTable.of(node(file, name));
  }

  private Rows<Any> rows(String file, String name) {
    return Rows.of(
        new AtType<>(Any.class, node(file, name), row -> new Any(Values.object(row))), database);
  }

  @BeforeAll
  static void read() throws IOException {
    graph = AtGraph.parse(Files.readString(SqliteTables.DIR.resolve("graph.json")));
  }

  @BeforeEach
  void open() throws IOException {
    database = SqliteTables.open();
  }

  private static Map<String, Object> sale(Object amount, Object points, Object channel) {
    return Map.of(
        "region", "java", "channel", channel, "currency", "EUR", "soldAt", 1_750_000_000_000L,
        "amount", amount, "quantity", 2, "points", points, "details", Map.of("kind", "k"));
  }

  @Test
  void storesAndFindsTheValuesOfRecords() {
    Rows<Any> sales = rows("sales.as", "Sale");
    Object id = sales.insert(sale(new BigDecimal("12.50"), 9_007_199_254_740_993L, Channel.WEB));
    sales.insertMany(List.of(sale(new BigDecimal("7"), 3, Channel.SHOP)));

    Map<String, Object> stored = sales.first(Map.of("id", id)).orElseThrow().toMap();
    assertEquals("9007199254740993", stored.get("points"));
    assertEquals("web", stored.get("channel"));
    assertEquals(0, new BigDecimal("12.5").compareTo(new BigDecimal((String) stored.get("amount"))));

    Map<String, Object> mine = Map.of("region", "java");
    assertEquals(1, sales.count(Map.of("region", "java", "channel", Channel.WEB)));
    assertEquals(
        2, sales.count(Map.of("$and", List.of(mine, Map.of("channel", Map.of("$in", List.of(Channel.values())))))));
    assertEquals(
        1, sales.count(Map.of("region", "java", "amount", Map.of("$gte", new BigDecimal("12.50")))));
    assertEquals(1, sales.count(Map.of("region", "java", "points", 9_007_199_254_740_993L)));

    sales.update(Map.of("id", id, "amount", new BigDecimal("1E+1"), "channel", Channel.SHOP));
    assertEquals(
        2, sales.updateMany(Map.of("region", "java", "channel", Channel.SHOP), Map.of("points", 4L)).matched());
    assertEquals(
        1, sales.within(Map.of("channel", Channel.SHOP), WriteRules.ALL, ReadRules.ALL)
            .count(Map.of("region", "java", "amount", BigDecimal.TEN)));
    assertEquals(2, sales.removeMany(Map.of("region", "java", "points", Map.of("$lte", 4L))));
  }

  @Test
  void refusesWhatIsNotExact() {
    Rows<Any> sales = rows("sales.as", "Sale");
    assertThrows(ValidationException.class, () -> sales.insert(sale(12.5, 1L, Channel.WEB)));
    assertThrows(
        ValidationException.class, () -> sales.insert(sale("1", new BigDecimal("1.5"), Channel.WEB)));
    // (nor can a database add to it without rounding)
    Object id = sales.insert(sale("1.5", 1L, Channel.WEB));
    assertThrows(
        ValidationException.class,
        () -> sales.update(Map.of("id", id, "amount", Map.of("$inc", BigDecimal.ONE))));
  }

  @Test
  void keepsEveryDigit() {
    AtTable sales = table("sales.as", "Sale");
    BigInteger large = BigInteger.TWO.pow(80);
    assertEquals(
        Map.of("amount", "12345678901234567.89", "points", large.toString()),
        JavaValues.row(sales, Map.of("amount", LONG, "points", large)));
    assertEquals(
        Map.of("$not", Map.of("amount", Map.of("$nin", List.of("12345678901234567.89")))),
        JavaValues.filter(
            sales, Map.of("$not", Map.of("amount", Map.of("$nin", List.of(LONG))))));
  }

  /** A field may be exact in one type of a union and a number in another. */
  @Test
  void looksIntoUnionsRelationsAndOperators() {
    assertEquals(
        Map.of("value", Map.of("amount", "1.5", "currency", "EUR"), "right", 3L),
        JavaValues.row(
            table("shop.as", "Coupon"),
            Map.of("value", Map.of("amount", new BigDecimal("1.5"), "currency", "EUR"), "right", 3L)));
    assertEquals(
        Map.of("value", Map.of("percent", new BigDecimal("1.5"))),
        JavaValues.row(
            table("shop.as", "Coupon"), Map.of("value", Map.of("percent", new BigDecimal("1.5")))));

    AtTable teams = table("orders.as", "Team");
    Any task = new Any(Map.of("ref", "A"));
    assertEquals(
        Map.of("tasks", Map.of("$insert", List.of(Map.of("cost", "2.50"), Map.of("ref", "A")))),
        JavaValues.row(
            teams,
            Map.of("tasks", Map.of("$insert", List.of(Map.of("cost", new BigDecimal("2.50")), task)))));
    assertEquals(
        Map.of("tasks", Map.of("$some", Map.of("cost", Map.of("$gt", "2.50")))),
        JavaValues.filter(
            teams, Map.of("tasks", Map.of("$some", Map.of("cost", Map.of("$gt", new BigDecimal("2.50")))))));
  }

  @Test
  void leavesPlainValuesAlone() {
    Map<String, Object> row = Map.of("region", "N", "details", Map.of("parts", 1.0));
    assertSame(row, JavaValues.row(table("sales.as", "Sale"), row));
    assertSame(row, JavaValues.filter(table("sales.as", "Sale"), row));
  }
}
