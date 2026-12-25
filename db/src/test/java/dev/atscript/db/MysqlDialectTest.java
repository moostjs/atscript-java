package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import java.lang.reflect.Proxy;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** What MySQL and MariaDB say differently. {@link MysqlTest} and the comparisons ask real ones. */
class MysqlDialectTest {
  private static final MysqlDialect DIALECT = MysqlDialect.INSTANCE;

  private static RuntimeException refused(int code, String message) {
    return DIALECT.refused(new Sql("SELECT 1", List.of()), new SQLException(message, "HY000", code));
  }

  private static AtColumn column(String design, String sqlType) {
    return AtColumn.computed("a", "a", design, null, sqlType, false);
  }

  @Test
  void bothAreTheSameDialect() {
    assertSame(DIALECT, Dialect.ofProduct("MySQL"));
    assertSame(DIALECT, Dialect.ofProduct("MariaDB"));
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "1139 | (conn=12) Regex error 'missing closing parenthesis at offset 1' | 400",
        "1292 | (conn=12) Incorrect datetime value: 'x' for column `a`.`b`.`c` at row 1 | 400",
        "1292 | Data truncation: Incorrect datetime value: 'x' for column 'c' at row 1 | 400",
        "1292 | (conn=12) Truncated incorrect DOUBLE value: '2024-02-30 00:00:00' | 400",
        "1264 | (conn=12) Out of range value for column 'n' at row 1 | 400",
        "1020 | (conn=12) Record has changed since last read in table 'authors' | 503",
        "1213 | (conn=12) Deadlock found when trying to get lock | 503",
      })
  void whatTheRequestIsToBlameForIsNoFailure(int code, String message, int status) {
    RequestException refused = assertInstanceOf(RequestException.class, refused(code, message));
    assertEquals(status, refused.status());
    assertEquals(-1, String.valueOf(refused.body()).indexOf("conn="), "the words of the driver");
  }

  @Test
  void anyOtherTruncatedNumberIsAFailure() {
    assertInstanceOf(
        DatabaseException.class, refused(1292, "(conn=12) Truncated incorrect DOUBLE value: 'abc'"));
  }

  @Test
  void aDuplicateIsNamedByItsKey() {
    ConstraintViolation twice =
        assertInstanceOf(
            ConstraintViolation.class,
            refused(1062, "(conn=12) Duplicate entry 'Ann' for key 'authors_name'"));
    assertEquals(ConstraintViolation.Kind.UNIQUE, twice.kind());
    assertEquals("authors_name", twice.name());
  }

  @Test
  void aCheckAndATriggerAreRules() {
    String check = "CONSTRAINT `positive` failed for `shop`.`items`";
    assertEquals(check, DIALECT.rule(new SQLException("(conn=7) " + check, "23000", 4025)));
    assertEquals(
        "Check constraint 'positive' is violated.",
        DIALECT.rule(new SQLException("Check constraint 'positive' is violated.", "HY000", 3819)));
    assertEquals("mine", DIALECT.rule(new SQLException("(conn=7) mine", "45000", 1644)));
    assertNull(DIALECT.rule(new SQLException("Column 'a' cannot be null", "23000", 1048)));
  }

  /** (MariaDB refuses the name of a total within an expression) */
  @Test
  void whetherATotalHasAValueIsAskedOfTheTotal() {
    assertEquals(
        "`most` ASC", DIALECT.order("`most`", "MAX(`n`)", false, true), "as it is by itself");
    assertEquals(
        "MAX(`n`) IS NULL ASC, `most` ASC", DIALECT.order("`most`", "MAX(`n`)", false, false));
  }

  private static Object read(AtColumn column, String type, Object value) throws SQLException {
    ResultSetMetaData names =
        (ResultSetMetaData)
            Proxy.newProxyInstance(
                MysqlDialectTest.class.getClassLoader(),
                new Class<?>[] {ResultSetMetaData.class},
                (proxy, method, args) -> type);
    ResultSet rows =
        (ResultSet)
            Proxy.newProxyInstance(
                MysqlDialectTest.class.getClassLoader(),
                new Class<?>[] {ResultSet.class},
                (proxy, method, args) -> method.getName().equals("wasNull") ? value == null : value);
    return DIALECT.reader(names, 1, column).read(rows, 1);
  }

  @Test
  void jsonIsReadWhateverTheDriverCallsIt() throws SQLException {
    AtColumn json = column("object", "JSON");
    assertEquals(Map.of("a", "b"), read(json, "JSON", "{\"a\":\"b\"}"));
    assertEquals(Map.of("a", "b"), read(json, "LONGTEXT", "{\"a\":\"b\"}"));
    assertEquals("{\"a\":\"b\"}", read(column("string", "LONGTEXT"), "LONGTEXT", "{\"a\":\"b\"}"));
  }

  @Test
  void numbersAreReadWhateverTheDriverCallsThem() throws SQLException {
    assertEquals(1L, read(column("boolean", "TINYINT(1)"), "BOOLEAN", 1L));
    assertEquals(7L, read(column("number", "INT UNSIGNED"), "INTEGER UNSIGNED", 7L));
  }

  /** (a driver counts none that stands in a comment) */
  @Test
  void noParameterStandsInWhatOnlyOneOfThemRuns() {
    Bucket bucket = new Bucket("m", column("number", "TIMESTAMP"), "month", "Europe/Paris", 1);
    for (String sql :
        List.of(
            DIALECT.distance("`at`", new Point(1, 2)).text(),
            DIALECT.within("`at`", new Point(1, 2), 3).text(),
            DIALECT.bucket("`t`", bucket))) {
      String both = sql.replaceAll("/\\*.*?\\*/", "");
      assertEquals(count(sql), count(both), sql);
    }
  }

  private static long count(String sql) {
    return sql.chars().filter(c -> c == '?').count();
  }
}
