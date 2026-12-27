package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * MySQL 8, and MariaDB from 11.4. A statement does not know which of them it is for: where they
 * differ, MySQL runs what stands in <code>/*!80003 … *&#47;</code> and MariaDB what stands in
 * <code>/*M! … *&#47;</code>. No parameter may stand in either, as drivers do not count it there.
 */
final class MysqlDialect extends Dialect {
  static final MysqlDialect INSTANCE = new MysqlDialect();

  /** Times a calendar is reckoned with; others are in no bucket. */
  private static final String FROM_TIME = "86400000";
  private static final String TO_TIME = "32503680000000";
  private static final String FROM_DATE = "'1970-01-02 00:00:00'";
  private static final String TO_DATE = "'3000-01-01 00:00:00'";
  private static final String EPOCH = "CAST('1970-01-01 00:00:00' AS DATETIME)";

  /** A time as a date of the calendar, with its digits after the second. */
  private static final Pattern DATE_TYPE =
      Pattern.compile("(?:TIMESTAMP|DATETIME)\\s*(?:\\(\\s*(\\d)\\s*\\))?");

  /** The digits an exact number has at most: a longer one is a floating one for the database. */
  private static final int MAX_DIGITS = 65;

  private static final int WGS84 = 4326;

  private static final Pattern NO_TIME =
      Pattern.compile(
          "^(?:Incorrect (?:datetime|timestamp|date) value"
              // (MariaDB, of a time a number is added to)
              + "|Truncated incorrect DOUBLE value: '\\d{4}-\\d\\d-\\d\\d )",
          Pattern.CASE_INSENSITIVE);

  /** What the drivers put before the words of the server. */
  private static final Pattern OF_DRIVER =
      Pattern.compile("^(?:\\(conn=\\d+\\) )?(?:Data truncation: )?");

  private static final Pattern DUPLICATE = Pattern.compile("(?s).*for key '(?:[^']*\\.)?([^'.]+)'");
  private static final Pattern REFERRING = Pattern.compile("fails \\((?:`[^`]*`\\.)?`([^`]+)`");
  private static final Pattern KEY = Pattern.compile("FOREIGN KEY \\(([^)]+)\\)");

  /** The zones each database is known to have. */
  private final Map<Database, Set<String>> zones =
      Collections.synchronizedMap(new WeakHashMap<>());

  private MysqlDialect() {}

  @Override
  String emptyValues() {
    return "unknown";
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** Names in backticks: in double quotes they are texts here. */
  @Override
  String text(String sql) {
    StringBuilder out = new StringBuilder(sql.length());
    boolean literal = false;
    boolean name = false;
    for (int i = 0; i < sql.length(); i++) {
      char c = sql.charAt(i);
      if (literal) {
        literal = c != '\'';
        out.append(c);
      } else if (name) {
        if (c == '"' && i + 1 < sql.length() && sql.charAt(i + 1) == '"') {
          out.append('"');
          i++;
        } else {
          name = c != '"';
          out.append(c == '"' ? "`" : c == '`' ? "``" : String.valueOf(c));
        }
      } else {
        literal = c == '\'';
        name = c == '"';
        out.append(name ? '`' : c);
      }
    }
    return out.toString();
  }

  /** Without a strict mode a wrong value is stored as another one, and nobody is told. */
  @Override
  void first(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("SELECT @@SESSION.sql_mode")) {
      result.next();
      if (!String.valueOf(result.getString(1)).matches(".*STRICT_(TRANS|ALL)_TABLES.*")) {
        throw new IllegalStateException(
            "MySQL is not in a strict mode, so it stores other values than it is given: add"
                + " STRICT_TRANS_TABLES to its sql_mode");
      }
    }
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  /** (any number is compared with any other one) */
  @Override
  int integerBits(String sqlType) {
    return 0;
  }

  @Override
  Object param(AtColumn column, Object value) {
    if (column.encrypted() || column.storage() == AtColumn.Storage.JSON) {
      return value;
    }
    Matcher date = DATE_TYPE.matcher(column.sqlType().trim().toUpperCase(Locale.ROOT));
    if (value instanceof Number time && date.matches()) {
      return date(time.doubleValue(), date.group(1) == null ? 0 : Integer.parseInt(date.group(1)));
    }
    return switch (column.design()) {
      case "long" -> {
        String exact = Numbers.longText(value);
        yield exact == null ? number(value) : new BigInteger(exact);
      }
      case "decimal" -> number(value);
      default -> value;
    };
  }

  /** (a time is counted up as the number its digits make) */
  @Override
  Object operand(AtColumn column, Object value) {
    return column.design().equals("number") ? value : param(column, value);
  }

  /** (a text compared with a number is a floating one for the database, and not exact) */
  private static Object number(Object value) {
    if (!(value instanceof String text) || !Numbers.isDecimalText(text)) {
      return value;
    }
    BigDecimal exact = new BigDecimal(Numbers.trim(text));
    return Math.max(exact.precision(), exact.scale()) <= MAX_DIGITS
            && exact.precision() - exact.scale() <= MAX_DIGITS
        ? exact
        : value;
  }

  private static String date(double time, int digits) {
    LocalDateTime date;
    try {
      date = LocalDateTime.ofInstant(Instant.ofEpochMilli((long) time), ZoneOffset.UTC);
    } catch (DateTimeException e) {
      throw noTime(time);
    }
    if (date.getYear() < 0 || date.getYear() > 9999) {
      throw noTime(time);
    }
    String text =
        String.format(
            Locale.ROOT,
            "%04d-%02d-%02d %02d:%02d:%02d",
            date.getYear(),
            date.getMonthValue(),
            date.getDayOfMonth(),
            date.getHour(),
            date.getMinute(),
            date.getSecond());
    return digits == 0
        ? text
        : text
            + String.format(Locale.ROOT, ".%03d", date.getNano() / 1_000_000)
                .substring(0, 1 + Math.min(digits, 3));
  }

  /** (the database would say so of the text of the date, and there is none) */
  private static RequestException noTime(double time) {
    return RequestException.invalidQuery(
        "", "Invalid date or time: " + AtJson.write(time) + " is past the calendar");
  }

  private static RequestException outOfRange() {
    return RequestException.invalidQuery("", RequestException.OUT_OF_RANGE);
  }

  @Override
  Sql oneOf(AtColumn column, List<Object> values) {
    return new Sql(
        Sql.quote(column.name()) + " IN ("
            + String.join(", ", Collections.nCopies(values.size(), "?")) + ")",
        values);
  }

  /** (whether the case matters is up to the column) */
  @Override
  Sql matches(AtColumn column, String text, String source, String flags) {
    return new Sql(text + " REGEXP ?", List.of(source));
  }

  @Override
  String digits(String number) {
    return "CAST(CAST(" + number + " AS SIGNED) AS CHAR)";
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  @Override
  boolean nullsLargest() {
    return false;
  }

  /**
   * (It has no words for it. Within an expression MySQL takes the name of a total for a column of that
   * name, and MariaDB refuses it.)
   */
  @Override
  String order(String key, String value, boolean descending, boolean first) {
    String order = key + (descending ? " DESC" : " ASC");
    return first == (descending == nullsLargest())
        ? order
        : value + " IS NULL " + (first ? "DESC" : "ASC") + ", " + order;
  }

  @Override
  String unlimited() {
    return " LIMIT 18446744073709551615";
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  @Override
  boolean filters() {
    return false;
  }

  @Override
  boolean namesBuckets() {
    return true;
  }

  @Override
  String floating(String expression) {
    return "CAST(" + expression + " AS DOUBLE)";
  }

  @Override
  String extreme(boolean least, boolean yesOrNo, String column) {
    return (least ? "MIN(" : "MAX(") + column + ")";
  }

  @Override
  String any(String column, AtColumn held) {
    return "MIN(" + column + ")";
  }

  @Override
  String countDistinct(List<String> columns) {
    return "COUNT(DISTINCT " + String.join(", ", columns) + ")";
  }

  @Override
  String bucket(String column, Bucket bucket) {
    String type = bucket.of().sqlType().trim().toUpperCase(Locale.ROOT);
    String time;
    String known;
    if (DATE_TYPE.matcher(type).matches()) {
      time = "CAST(" + column + " AS DATETIME)";
      known = time + " >= " + FROM_DATE + " AND " + time + " < " + TO_DATE;
    } else {
      time = "(" + EPOCH + " + INTERVAL FLOOR(" + column + " / 1000) SECOND)";
      known = column + " >= " + FROM_TIME + " AND " + column + " < " + TO_TIME;
    }
    String wall =
        bucket.zone().equals("UTC")
            ? time
            : wall(time, "'" + bucket.zone() + "'");
    String day = "DATE(" + wall + ")";
    String start =
        switch (bucket.unit()) {
          case "hour" -> wall;
          case "day" -> day;
          case "week" ->
              "DATE_SUB(" + day + ", INTERVAL ((WEEKDAY(" + day + ") + 1 - " + bucket.weekStart()
                  + " + 7) % 7) DAY)";
          case "month" -> "DATE_SUB(" + day + ", INTERVAL DAYOFMONTH(" + day + ") - 1 DAY)";
          case "quarter" ->
              "(MAKEDATE(YEAR(" + day + "), 1) + INTERVAL (QUARTER(" + day + ") - 1) QUARTER)";
          case "year" -> "MAKEDATE(YEAR(" + day + "), 1)";
          default -> throw new IllegalArgumentException("Unknown unit: " + bucket.unit());
        };
    String format = bucket.unit().equals("hour") ? "%Y-%m-%dT%H:00" : "%Y-%m-%d";
    return "CASE WHEN " + known + " THEN DATE_FORMAT(" + start + ", '" + format + "') END";
  }

  /**
   * A time in UTC as the clocks of a zone show it. That of MariaDB ends in 2038 and gives a later
   * time back as it is: there the difference is the one at the end of 2037, as on MySQL, whose zones
   * end then too.
   */
  private static String wall(String time, String zone) {
    String at = "LEAST(" + time + ", CAST('2037-12-31 00:00:00' AS DATETIME))";
    return "/*!80003 CONVERT_TZ(" + time + ", '+00:00', " + zone + ") */ /*M! (" + time
        + " + INTERVAL TIMESTAMPDIFF(SECOND, " + at + ", CONVERT_TZ(" + at + ", '+00:00', " + zone
        + ")) SECOND) */";
  }

  /** A zone it does not have gives no error, but no time either: it is asked for each one once. */
  @Override
  void checkZone(Database database, String zone) {
    Set<String> known = zones.computeIfAbsent(database, one -> ConcurrentHashMap.newKeySet());
    if (zone.equals("UTC") || known.contains(zone)) {
      return;
    }
    String then = "CONVERT_TZ('2040-06-01 12:00:00', '+00:00', ";
    long problem =
        database.count(
            new Sql(
                "SELECT CASE WHEN " + then + "?) IS NULL THEN 1 WHEN /*!80003 TIMESTAMPDIFF(MINUTE,"
                    + " '2040-06-01 12:00:00', " + then + "'+01:00')) */ /*M! 60 */ = 60"
                    + " THEN 0 ELSE 2 END",
                List.of(zone)));
    if (problem != 0) {
      throw RequestException.unavailable(
          "$select",
          "MySQL cannot convert to time zone \"" + zone + "\": "
              + (problem == 1
                  ? "its time zone tables are not loaded or lack this zone — load them with"
                      + " mysql_tzinfo_to_sql (MariaDB: mariadb-tzinfo-to-sql)"
                  : "its CONVERT_TZ does not convert instants after 2038 — MySQL 8.0.28 or later"
                      + " (64-bit) is required"),
          "BUCKET_TZ_UNAVAILABLE");
    }
    known.add(zone);
  }

  // ── Places ────────────────────────────────────────────────────────────────

  /** (MariaDB has no way to give a point its reference system, and compares without) */
  @Override
  Sql distance(String column, Point point) {
    return new Sql(
        "ST_Distance_Sphere(" + column + ", /*!80003 ST_SRID( */ POINT(?, ?) /*!80003 , " + WGS84
            + ") */)",
        List.of(point.lng(), point.lat()));
  }

  @Override
  Sql within(String column, Point point, double meters) {
    return new Sql(
        distance(column, point).text() + " <= ?", List.of(point.lng(), point.lat(), meters));
  }

  @Override
  Sql around(String column, Point point, double meters) {
    return Sql.ALWAYS;
  }

  // ── Searches ──────────────────────────────────────────────────────────────

  @Override
  SearchIndex searchIndex(Map<String, Object> raw, AtTable table) {
    return new MysqlSearchIndex(raw, table);
  }

  @Override
  boolean vectors(Database database) {
    return false;
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Override
  String rowId() {
    throw new IllegalStateException("MySQL has no other key than the primary one");
  }

  @Override
  boolean insertsRows() {
    return true;
  }

  @Override
  String noColumns(int rows) {
    return " () VALUES " + String.join(", ", Collections.nCopies(rows, "()"));
  }

  @Override
  boolean returnsRows() {
    return false;
  }

  @Override
  boolean limitsWrites() {
    return true;
  }

  @Override
  String lastOne() {
    return " LIMIT 1";
  }

  @Override
  boolean readsWritten() {
    return false;
  }

  @Override
  String locked() {
    return " FOR UPDATE";
  }

  /** (little-endian: the reference system, then a point as every database writes it) */
  @Override
  Object place(String columnType, double lng, double lat) {
    return columnType.toUpperCase(Locale.ROOT).matches("GEOMETRY|POINT")
        ? ByteBuffer.allocate(25)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(WGS84)
            .put((byte) 1)
            .putInt(1)
            .putDouble(lng)
            .putDouble(lat)
            .array()
        : null;
  }

  /** (up to the collation of the table) */
  @Override
  boolean exactTexts() {
    return false;
  }

  @Override
  boolean namesKeys() {
    return true;
  }

  // ── Values ────────────────────────────────────────────────────────────────

  @Override
  void bind(PreparedStatement statement, int at, Object param) throws SQLException {
    if (param == null) {
      statement.setNull(at, Types.NULL);
    } else if (param instanceof BigInteger n) {
      statement.setBigDecimal(at, new BigDecimal(n));
    } else if (param instanceof BigDecimal n) {
      statement.setBigDecimal(at, n);
    } else if (param instanceof Number n) {
      String text = JsValues.number(n.doubleValue());
      if (text.indexOf('e') < 0) {
        statement.setBigDecimal(at, new BigDecimal(text));
      } else {
        statement.setDouble(at, n.doubleValue());
      }
    } else if (param instanceof Boolean yes) {
      statement.setInt(at, yes ? 1 : 0);
    } else if (param instanceof byte[] bytes) {
      statement.setBytes(at, bytes);
    } else {
      statement.setString(
          at,
          param instanceof List || param instanceof Map
              ? AtJson.write(param)
              : wellFormed(param.toString()));
    }
  }

  @Override
  Reader reader(ResultSetMetaData result, int at, AtColumn column) throws SQLException {
    if (column.point()) {
      return (rows, i) -> point(rows, i);
    }
    // (MariaDB keeps JSON as a text, and calls it one)
    String type =
        "JSON".equalsIgnoreCase(column.sqlType())
            ? "JSON"
            : result.getColumnTypeName(at).toUpperCase(Locale.ROOT);
    if (type.startsWith("TIMESTAMP") || type.startsWith("DATETIME")) {
      return column.design().equals("number") ? (rows, i) -> time(rows.getString(i)) : ResultSet::getString;
    }
    return switch (type) {
      case "JSON" ->
          (rows, i) -> {
            String json = rows.getString(i);
            return json == null ? null : AtJson.parse(json);
          };
      case "BIT", "BOOLEAN", "TINYINT", "TINYINT UNSIGNED", "SMALLINT", "SMALLINT UNSIGNED", "MEDIUMINT",
              "MEDIUMINT UNSIGNED", "INT", "INT UNSIGNED", "INTEGER",
              "INTEGER UNSIGNED", "YEAR" ->
          (rows, i) -> {
            long n = rows.getLong(i);
            return rows.wasNull() ? null : (Object) n;
          };
      case "BIGINT", "BIGINT UNSIGNED" ->
          (rows, i) -> {
            BigDecimal n = rows.getBigDecimal(i);
            // (past what a JavaScript number holds: exact, as text)
            return n == null
                ? null
                : Math.abs(n.doubleValue()) <= Numbers.MAX_SAFE
                    ? (Object) n.longValue()
                    : n.toPlainString();
          };
      // (0.1 as written, not the nearest double to the nearest float)
      case "DOUBLE", "FLOAT" ->
          (rows, i) -> {
            String n = rows.getString(i);
            return n == null ? null : Numbers.number(Double.parseDouble(n));
          };
      case "DECIMAL", "DECIMAL UNSIGNED" ->
          (rows, i) -> {
            BigDecimal n = rows.getBigDecimal(i);
            return n == null ? null : n.toPlainString();
          };
      default -> ResultSet::getString;
    };
  }

  private static Object point(ResultSet rows, int i) throws SQLException {
    byte[] bytes = rows.getBytes(i);
    if (bytes == null) {
      return null;
    }
    ByteBuffer point =
        ByteBuffer.wrap(bytes)
            .order(bytes[4] == 1 ? ByteOrder.LITTLE_ENDIAN : ByteOrder.BIG_ENDIAN);
    return List.of(Numbers.number(point.getDouble(9)), Numbers.number(point.getDouble(17)));
  }

  /** The milliseconds of {@code 2024-02-26 13:05:00.5}, which is in UTC. */
  private static Object time(String date) {
    if (date == null) {
      return null;
    }
    String iso = date.replace(' ', 'T');
    return LocalDateTime.parse(iso).toInstant(ZoneOffset.UTC).toEpochMilli();
  }

  // ── Errors ────────────────────────────────────────────────────────────────

  private static String message(SQLException e) {
    return OF_DRIVER.matcher(String.valueOf(e.getMessage())).replaceFirst("");
  }

  /** (a wait that took too long takes back the statement only, unless the server is set up otherwise) */
  @Override
  boolean over(Connection connection, SQLException e) throws SQLException {
    int code = e.getErrorCode();
    if (code != 1205) {
      return code == 1213 || code == 1020 || code == 1206;
    }
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("SELECT @@innodb_rollback_on_timeout")) {
      return result.next() && result.getBoolean(1);
    }
  }

  /** (a CHECK of MySQL, one of MariaDB, and what a trigger says with SIGNAL) */
  @Override
  String rule(SQLException e) {
    int code = e.getErrorCode();
    return code == 3819 || code == 4025 || code == 1644 || "45000".equals(e.getSQLState())
        ? message(e)
        : null;
  }

  @Override
  RuntimeException refused(Sql sql, SQLException e) {
    String message = message(e);
    int code = e.getErrorCode();
    return switch (code) {
      case 1062, 1586 -> {
        Matcher name = DUPLICATE.matcher(message);
        yield new ConstraintViolation(
            ConstraintViolation.Kind.UNIQUE, name.find() ? name.group(1) : null, List.of(), null, e);
      }
      case 1451 -> {
        Matcher by = REFERRING.matcher(message);
        yield new ConstraintViolation(
            ConstraintViolation.Kind.STILL_REFERENCED,
            null,
            List.of(),
            by.find() ? by.group(1) : null,
            e);
      }
      case 1452 -> {
        Matcher key = KEY.matcher(message);
        List<String> columns =
            key.find()
                ? Arrays.stream(key.group(1).split(","))
                    .map(column -> column.trim().replaceAll("^`|`$", ""))
                    .collect(Collectors.toCollection(ArrayList::new))
                : List.of();
        yield new ConstraintViolation(
            ConstraintViolation.Kind.MISSING_TARGET, null, columns, null, e);
      }
      case 1213 -> RequestException.busy("DEADLOCK", message);
      // (MariaDB, of a row another transaction has changed since this one began)
      case 1020 -> RequestException.busy("SERIALIZATION_FAILURE", message);
      case 1205, 3572 -> RequestException.busy("LOCK_TIMEOUT", message);
      case 1264, 1690 -> outOfRange();
      case 1406 -> RequestException.invalidQuery("", "Value too long: " + message);
      // (the first of a write, the other of a comparison)
      case 1292, 1525 ->
          NO_TIME.matcher(message).find()
              ? RequestException.invalidQuery("", "Invalid date or time: " + message)
              : new DatabaseException(sql, e);
      default ->
          // (the errors of its regular expressions, and the one of MariaDB)
          code == 1139 || code >= 3684 && code <= 3700 || code == 3887 || code == 3900
              ? RequestException.invalidQuery("", "Invalid pattern ($regex): " + message)
              : new DatabaseException(sql, e);
    };
  }
}
