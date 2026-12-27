package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.db.VectorSearch.Metric;
import dev.atscript.internal.JsValues;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** SQL Server 2022, and Azure SQL. */
final class MssqlDialect extends Dialect {
  static final MssqlDialect INSTANCE = new MssqlDialect();

  /** The level of a database of SQL Server 2022. */
  private static final int LEAST_LEVEL = 160;

  /** Fewer than it takes: the driver needs some for itself. */
  private static final int MAX_PARAMS = 2000;

  private static final int MAX_ROWS = 1000;

  /** Longer lists are one parameter. */
  private static final int MAX_LIST = 200;

  /** The digits a DECIMAL has at most. */
  private static final int MAX_DIGITS = 38;

  private static final int WGS84 = 4326;

  /** What is before the numbers of a vector: marks, and how many there are. */
  private static final int VECTOR_HEAD = 8;

  private static final MathContext FLOAT_DIGITS = new MathContext(8);

  /** Times a calendar is reckoned with; others are in no bucket. */
  private static final String FROM_TIME = "86400000";
  private static final String TO_TIME = "32503680000000";
  private static final String FROM_DATE = "'1970-01-02'";
  private static final String TO_DATE = "'3000-01-01'";

  /** The types of whole numbers, whose sums and averages would be of the same type. */
  private static final Set<String> WHOLE = Set.of("TINYINT", "SMALLINT", "INT", "BIGINT");

  private static final Pattern NULL_INTO = Pattern.compile("into column '([^']+)'");

  /** How a write begins that tells the keys of its rows. */
  private static final String TELLING = "DECLARE @keys TABLE (";

  /** The first number of an error of somebody's own code. */
  private static final int USER_ERROR = 50_000;

  private static final Pattern DECIMAL =
      Pattern.compile(
          "(?:DECIMAL|NUMERIC)\\s*\\(\\s*(\\d+)\\s*(?:,\\s*(\\d+)\\s*)?\\)",
          Pattern.CASE_INSENSITIVE);

  /** The decimals an average has at least. */
  private static final int AVERAGE_SCALE = 6;

  private static final Pattern DATE_TYPE = Pattern.compile("(?:DATETIME2|DATETIMEOFFSET|DATETIME)\\b.*");

  /** A type without what else its column says. */
  private static final Pattern TYPE = Pattern.compile("^\\s*(\\w+(?:\\s*\\([^)]*\\))?)");

  private static final Pattern UNIQUE =
      Pattern.compile("(?:unique index|constraint) '([^']+)'", Pattern.CASE_INSENSITIVE);

  private static final Pattern FOREIGN = Pattern.compile("constraint \"([^\"]+)\"");

  private static final Pattern REFERRING = Pattern.compile("table \"(?:[^\"]*\\.)?([^\".]+)\"");

  /**
   * The name Windows has for each time zone; the server knows no other. As CLDR 49.1 lists them, but
   * for three places whose clocks changed since: Scoresbysund, Casey and Vostok are there with the
   * zones that are right from April 2024 on.
   */
  private static final Map<String, String> ZONES = zones();

  private MssqlDialect() {}

  @Override
  String emptyValues() {
    return "unknown";
  }

  private static Map<String, String> zones() {
    try (BufferedReader in =
        new BufferedReader(
            new InputStreamReader(
                MssqlDialect.class.getResourceAsStream("windows-zones.txt"),
                StandardCharsets.UTF_8))) {
      Map<String, String> out = new HashMap<>();
      for (String line; (line = in.readLine()) != null; ) {
        int is = line.indexOf('=');
        for (String zone : line.substring(is + 1).split(" ")) {
          out.put(zone, line.substring(0, is));
        }
      }
      return out;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ── Connections ───────────────────────────────────────────────────────────

  @Override
  void first(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result =
            statement.executeQuery(
                "SELECT compatibility_level FROM sys.databases WHERE name = DB_NAME()")) {
      if (result.next() && result.getInt(1) < LEAST_LEVEL) {
        throw new IllegalStateException(
            "The compatibility level of the database is " + result.getInt(1) + ": Atscript needs "
                + LEAST_LEVEL + " or more, which SQL Server 2022 and Azure SQL have");
      }
    }
  }

  /**
   * A write that tells its keys gives them last. What a trigger selects comes before, and an error of
   * the trigger after that only shows once it is read past.
   */
  @Override
  <R> R read(
      Sql sql, PreparedStatement statement, List<AtColumn> columns, JdbcDatabase.Work<R> work)
      throws SQLException {
    if (!sql.text().startsWith(TELLING)) {
      return super.read(sql, statement, columns, work);
    }
    R out = null;
    boolean rows = statement.execute();
    while (rows || statement.getUpdateCount() != -1) {
      if (rows) {
        try (ResultSet result = statement.getResultSet()) {
          if (named(result.getMetaData(), columns)) {
            out = work.from(result);
          }
        }
      }
      rows = statement.getMoreResults();
    }
    return out;
  }

  private static boolean named(ResultSetMetaData result, List<AtColumn> columns)
      throws SQLException {
    if (result.getColumnCount() != columns.size()) {
      return false;
    }
    for (int i = 0; i < columns.size(); i++) {
      if (!columns.get(i).name().equals(result.getColumnLabel(i + 1))) {
        return false;
      }
    }
    return true;
  }

  /** (the statements of a trigger may count as well: they come first) */
  @Override
  long write(PreparedStatement statement) throws SQLException {
    long out = 0;
    boolean rows = statement.execute();
    long count = rows ? 0 : statement.getLargeUpdateCount();
    while (rows || count != -1) {
      out = rows ? out : count;
      rows = statement.getMoreResults();
      count = rows ? 0 : statement.getLargeUpdateCount();
    }
    return out;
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
    if (value instanceof Number time && dated(column)) {
      return date(time.doubleValue());
    }
    if (value instanceof Number n && textual(column)) {
      // (the database would write six digits of it)
      return JsValues.number(n.doubleValue());
    }
    return switch (column.design()) {
      case "long" -> {
        String exact = Numbers.longText(value);
        yield exact == null ? exact(value) : new BigInteger(exact);
      }
      case "decimal" -> exact(value);
      default -> value;
    };
  }

  private static boolean textual(AtColumn column) {
    return type(column).endsWith("CHAR");
  }

  private static boolean dated(AtColumn column) {
    return DATE_TYPE.matcher(column.sqlType().trim().toUpperCase(Locale.ROOT)).matches();
  }

  /** (compared with a floating number, an exact one is made floating as well) */
  private static Object exact(Object value) {
    String text =
        value instanceof String s
            ? s
            : value instanceof Number n ? JsValues.number(n.doubleValue()) : null;
    if (text == null || !Numbers.isDecimalText(text)) {
      return value;
    }
    BigDecimal exact = new BigDecimal(Numbers.trim(text));
    return Math.max(exact.precision(), exact.scale()) <= MAX_DIGITS
            && exact.precision() - exact.scale() <= MAX_DIGITS
        ? exact
        : value;
  }

  private static LocalDateTime date(double time) {
    LocalDateTime date;
    try {
      date = LocalDateTime.ofInstant(Instant.ofEpochMilli((long) time), ZoneOffset.UTC);
    } catch (DateTimeException e) {
      throw noTime(time);
    }
    if (date.getYear() < 1 || date.getYear() > 9999) {
      throw noTime(time);
    }
    return date;
  }

  /** (the database would say so of the text of the date, and there is none) */
  private static RequestException noTime(double time) {
    return RequestException.invalidQuery(
        "", "Invalid date or time: " + AtJson.write(time) + " is past the calendar");
  }

  @Override
  Sql oneOf(AtColumn column, List<Object> values) {
    return in(column, Sql.quote(column.name()), values, false);
  }

  @Override
  Sql in(AtColumn column, String expression, List<Object> values, boolean not) {
    if (values.size() <= MAX_LIST) {
      return super.in(column, expression, values, not);
    }
    return new Sql(
        expression + (not ? " NOT" : "") + " IN (SELECT \"v\" FROM OPENJSON(?) WITH (\"v\" "
            + valueType(column) + " '$'))",
        List.of(new Sql.Array(values)));
  }

  /** The type of the values of a list: that of the column, so that its index is of use. */
  private static String valueType(AtColumn column) {
    Matcher type = TYPE.matcher(column.sqlType());
    if (type.find()) {
      return type.group(1);
    }
    return switch (column.design()) {
      case "number" -> "FLOAT";
      case "boolean" -> "BIT";
      case "decimal", "long" -> "DECIMAL(38, 10)";
      default -> "NVARCHAR(4000)";
    };
  }

  @Override
  boolean comparesRows() {
    return false;
  }

  @Override
  int maxParams() {
    return MAX_PARAMS;
  }

  /**
   * What LIKE can say, it does: every version has it, and it may use an index. For the rest there are
   * regular expressions from SQL Server 2025 on.
   */
  @Override
  Sql matches(AtColumn column, String text, String source, String flags) {
    boolean anyCase = flags.contains("i");
    String like;
    try {
      like = SqliteDialect.like(source, "SQL Server", "[]");
    } catch (RequestException e) {
      return new Sql(
          "REGEXP_LIKE(" + text + ", ?, " + (anyCase ? "'i'" : caseOf(column)) + ")",
          List.of(source));
    }
    return new Sql(
        text + (anyCase ? " COLLATE Latin1_General_100_CI_AS_SC" : "") + " LIKE ? ESCAPE '\\'",
        List.of(like));
  }

  /** The flag that says of letters what the collation of the column says, as LIKE has it. */
  private static String caseOf(AtColumn column) {
    Object own = column.type() == null ? null : column.type().meta("db.column.collate");
    return own == null
        ? "CASE WHEN CAST(DATABASEPROPERTYEX(DB_NAME(), 'Collation') AS NVARCHAR(128)) LIKE"
            + " '%[_]CI[_]%' THEN 'i' ELSE 'c' END"
        : own.equals("binary") ? "'c'" : "'i'";
  }

  @Override
  String digits(String number) {
    return "CAST(CAST(" + number + " AS BIGINT) AS NVARCHAR(20))";
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  @Override
  boolean nullsLargest() {
    return false;
  }

  /** (it has no words for it, and knows the name of a total only by itself) */
  @Override
  String order(String key, String value, boolean descending, boolean first) {
    String order = key + (descending ? " DESC" : " ASC");
    return first == (descending == nullsLargest())
        ? order
        : "CASE WHEN " + value + " IS NULL THEN " + (first ? "0 ELSE 1" : "1 ELSE 0") + " END, "
            + order;
  }

  @Override
  String unlimited() {
    return "";
  }

  @Override
  void page(StringBuilder text, List<Object> params, boolean ordered, Long limit, Long skip) {
    if (limit == null && skip == null) {
      return;
    }
    if (limit != null && limit == 0) {
      // (a page has one row at least)
      text.insert(text.indexOf("SELECT") + "SELECT".length(), " TOP (0)");
      return;
    }
    // (a page is a part of an order)
    text.append(ordered ? "" : " ORDER BY (SELECT NULL)").append(" OFFSET ? ROWS");
    params.add(skip == null ? 0L : skip);
    if (limit != null) {
      text.append(" FETCH NEXT ? ROWS ONLY");
      params.add(limit);
    }
  }

  @Override
  void first(StringBuilder text, List<Object> params, boolean ordered, long limit) {
    page(text, params, ordered, limit, null);
  }

  /** (it asks for one all the same) */
  @Override
  String unnamed(String expression) {
    return expression + " AS \"_n\"";
  }

  @Override
  String numberedBy(String orderBy) {
    return orderBy.isEmpty() ? " ORDER BY (SELECT NULL)" : orderBy;
  }

  /** (without it, it orders by no text of any length) */
  @Override
  String frame() {
    return " ROWS UNBOUNDED PRECEDING";
  }

  @Override
  boolean ordersInside() {
    return false;
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  @Override
  boolean filters() {
    return false;
  }

  /** (a condition is no value) */
  @Override
  Sql flag(Sql condition) {
    return Sql.join(List.of(condition), "", "CASE WHEN ", " THEN 1 ELSE 0 END");
  }

  @Override
  String isSet(String flag) {
    return flag + " = 1";
  }

  @Override
  String total(String function, AtColumn column, String of) {
    if (column == null || !column.design().equals("number") && !WHOLE.contains(type(column))) {
      String wide = column != null && function.equals("AVG") ? widened(column) : null;
      return super.total(function, column, wide == null ? of : "CAST(" + of + " AS " + wide + ")");
    }
    // (numbers of a type for whole ones, whose sum it would have to fit; an average that is exact
    // has six decimals)
    boolean exact = column.design().equals("long");
    boolean whole = exact || !function.equals("AVG");
    String as =
        type(column).equals("BIGINT") && whole
            ? "DECIMAL(38, 0)"
            : WHOLE.contains(type(column)) && whole ? "BIGINT" : "FLOAT";
    return function + "(CAST(" + of + " AS " + as + "))";
  }

  /** The type in which a DECIMAL has four more decimals, as its average should; or null. */
  private static String widened(AtColumn column) {
    Matcher type = DECIMAL.matcher(column.sqlType().trim());
    if (!type.matches()) {
      return null;
    }
    int digits = Integer.parseInt(type.group(1));
    int scale = type.group(2) == null ? 0 : Integer.parseInt(type.group(2));
    int wide = Math.min(scale + 4, MAX_DIGITS - (digits - scale));
    return wide > Math.max(scale, AVERAGE_SCALE) ? "DECIMAL(38, " + wide + ")" : null;
  }

  private static String type(AtColumn column) {
    String type = column.sqlType().trim().toUpperCase(Locale.ROOT);
    int end = 0;
    while (end < type.length() && Character.isLetterOrDigit(type.charAt(end))) {
      end++;
    }
    return type.substring(0, end);
  }

  @Override
  String floating(String expression) {
    return "CAST(" + expression + " AS FLOAT)";
  }

  @Override
  String extreme(boolean least, boolean yesOrNo, String column) {
    return (least ? "MIN(" : "MAX(") + (yesOrNo ? "CAST(" + column + " AS TINYINT)" : column) + ")";
  }

  @Override
  String any(String column, AtColumn held) {
    return extreme(true, held != null && type(held).equals("BIT"), column);
  }

  @Override
  String together(List<String> columns) {
    return "JSON_ARRAY(" + String.join(", ", columns) + ")";
  }

  @Override
  String bucket(String column, Bucket bucket) {
    String time;
    String known;
    if (dated(bucket.of())) {
      time = "CAST(" + column + " AS DATETIME2(3))";
      known = column + " >= " + FROM_DATE + " AND " + column + " < " + TO_DATE;
    } else {
      // (days and seconds apart: it adds no number of seconds past an INT)
      String seconds = "CAST(FLOOR(" + column + " / 1000) AS BIGINT)";
      time =
          "DATEADD(SECOND, " + seconds + " % 86400, DATEADD(DAY, " + seconds
              + " / 86400, CAST('1970-01-01' AS DATETIME2(3))))";
      known = column + " >= " + FROM_TIME + " AND " + column + " < " + TO_TIME;
    }
    String wall =
        bucket.zone().equals("UTC")
            ? time
            : "CAST(" + time + " AT TIME ZONE 'UTC' AT TIME ZONE '" + windows(bucket.zone())
                + "' AS DATETIME2(3))";
    String text =
        switch (bucket.unit()) {
          case "hour" -> "CONCAT(CONVERT(NVARCHAR(13), " + wall + ", 126), ':00')";
          // (the first of January of the year 1 was a Monday)
          case "week" ->
              day(
                  "DATE_BUCKET(WEEK, 1, CAST(" + wall + " AS DATE), CAST('0001-01-0"
                      + (bucket.weekStart() == 0 ? 7 : bucket.weekStart()) + "' AS DATE))");
          case "day", "month", "quarter", "year" ->
              day("DATETRUNC(" + bucket.unit().toUpperCase(Locale.ROOT) + ", " + wall + ")");
          default -> throw new IllegalArgumentException("Unknown unit: " + bucket.unit());
        };
    return "CASE WHEN " + known + " THEN " + text + " END";
  }

  private static String day(String date) {
    return "CONVERT(NVARCHAR(10), " + date + ", 23)";
  }

  private static String windows(String zone) {
    String name = ZONES.get(zone);
    if (name == null) {
      throw RequestException.unavailable(
          "$select",
          "SQL Server has no time zone for \"" + zone + "\"",
          "BUCKET_TZ_UNAVAILABLE");
    }
    return name.replace("'", "''");
  }

  @Override
  void checkZone(Database database, String zone) {
    if (!zone.equals("UTC")) {
      windows(zone);
    }
  }

  // ── Places ────────────────────────────────────────────────────────────────

  @Override
  Sql distance(String column, Point point) {
    return new Sql(
        column + ".STDistance(geography::Point(?, ?, " + WGS84 + "))",
        List.of(point.lat(), point.lng()));
  }

  @Override
  Sql within(String column, Point point, double meters) {
    return new Sql(
        distance(column, point).text() + " <= ?", List.of(point.lat(), point.lng(), meters));
  }

  /** (the condition on the distance is the one its index serves) */
  @Override
  Sql around(String column, Point point, double meters) {
    return Sql.ALWAYS;
  }

  // ── Searches ──────────────────────────────────────────────────────────────

  @Override
  SearchIndex searchIndex(Map<String, Object> raw, AtTable table) {
    return new MssqlSearchIndex(raw, table);
  }

  @Override
  boolean vectors(Database database) {
    return MssqlServer.vectors(database);
  }

  @Override
  String apart(String column, Metric metric, int size) {
    String name =
        switch (metric) {
          case COSINE -> "cosine";
          case EUCLIDEAN -> "euclidean";
          case DOT_PRODUCT -> "dot";
        };
    return "VECTOR_DISTANCE('" + name + "', " + column + ", CAST(? AS VECTOR(" + size + ")))";
  }

  @Override
  boolean keepsTies() {
    return false;
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Override
  String rowId() {
    throw new IllegalStateException("SQL Server limits writes itself");
  }

  @Override
  boolean insertsRows() {
    return true;
  }

  @Override
  int maxRows(boolean empty) {
    return empty ? 1 : MAX_ROWS;
  }

  @Override
  String noColumns(int rows) {
    return " DEFAULT VALUES";
  }

  @Override
  boolean guardsNumbers() {
    return true;
  }

  /**
   * The rows of a list have one type for each column, which would not be that of the column here:
   * 12.5 beside 5 would be 13. (A text that is too long for its column is to be refused, not cut.)
   */
  @Override
  String listed(AtColumn column) {
    return "CAST(? AS " + (textual(column) ? "NVARCHAR(MAX)" : valueType(column)) + ")";
  }

  @Override
  String numbering(String table, String insert) {
    return "SET IDENTITY_INSERT " + table + " ON; " + insert + "; SET IDENTITY_INSERT " + table
        + " OFF";
  }

  /** (into a variable: a table with a trigger takes no OUTPUT without INTO) */
  @Override
  Sql returning(Sql write, int at, List<AtColumn> columns) {
    StringBuilder types = new StringBuilder();
    StringBuilder out = new StringBuilder();
    for (AtColumn column : columns) {
      String name = Sql.quote(column.name());
      types.append(types.isEmpty() ? "" : ", ").append(name).append(" ").append(valueType(column));
      out.append(out.isEmpty() ? " OUTPUT " : ", ").append("INSERTED.").append(name);
    }
    return new Sql(
        TELLING + types + "); " + write.text().substring(0, at) + out
            + " INTO @keys" + write.text().substring(at) + "; SELECT " + RowSql.names(columns)
            + " FROM @keys",
        write.params());
  }

  @Override
  boolean ignoresTaken() {
    return false;
  }

  @Override
  boolean limitsWrites() {
    return true;
  }

  @Override
  String one(String verb) {
    return verb + " TOP (1)";
  }

  @Override
  String locked() {
    return "";
  }

  /** (an UPDLOCK gets along with a share lock: two that then write the row would block each other) */
  @Override
  String lockedTable() {
    return " WITH (XLOCK, ROWLOCK)";
  }

  /** (as the server keeps a point: the reference system, two marks, and here the latitude first) */
  @Override
  Object place(String columnType, double lng, double lat) {
    return columnType.toUpperCase(Locale.ROOT).endsWith("GEOGRAPHY")
        ? ByteBuffer.allocate(22)
            .order(ByteOrder.LITTLE_ENDIAN)
            .putInt(WGS84)
            .put((byte) 1)
            .put((byte) 12)
            .putDouble(lat)
            .putDouble(lng)
            .array()
        : null;
  }

  /** (up to the collation of the database) */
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
      // (without a type it would be a binary one, which is nothing for a date)
      statement.setNull(at, Types.NVARCHAR);
    } else if (param instanceof BigInteger n) {
      if (n.bitLength() < Long.SIZE) {
        statement.setLong(at, n.longValue());
      } else {
        statement.setBigDecimal(at, new BigDecimal(n));
      }
    } else if (param instanceof BigDecimal n) {
      statement.setBigDecimal(at, n);
    } else if (param instanceof Number n) {
      double value = n.doubleValue();
      if (value != Math.rint(value) || Math.abs(value) > Numbers.MAX_SAFE) {
        statement.setDouble(at, value);
      } else if (Math.abs(value) <= Integer.MAX_VALUE) {
        statement.setInt(at, (int) value);
      } else {
        statement.setLong(at, (long) value);
      }
    } else if (param instanceof Boolean yes) {
      statement.setBoolean(at, yes);
    } else if (param instanceof LocalDateTime time) {
      statement.setObject(at, time);
    } else if (param instanceof byte[] bytes) {
      statement.setBytes(at, bytes);
    } else if (param instanceof Sql.Array array) {
      statement.setNString(at, AtJson.write(array.values().stream().map(MssqlDialect::json).toList()));
    } else {
      statement.setNString(
          at,
          param instanceof List || param instanceof Map
              ? AtJson.write(param)
              : wellFormed(param.toString()));
    }
  }

  /** (exact numbers as texts, which their type reads without a loss) */
  private static Object json(Object value) {
    return value instanceof BigInteger || value instanceof LocalDateTime
        ? value.toString()
        : value instanceof BigDecimal n ? n.toPlainString() : value;
  }

  @Override
  Reader reader(ResultSetMetaData result, int at, AtColumn column) throws SQLException {
    if (column.point()) {
      return (rows, i) -> point(rows, i);
    }
    String type = result.getColumnTypeName(at).toUpperCase(Locale.ROOT);
    return switch (type.indexOf(' ') < 0 ? type : type.substring(0, type.indexOf(' '))) {
      case "DATETIME2", "DATETIME", "SMALLDATETIME" ->
          column.design().equals("number")
              ? (rows, i) -> {
                LocalDateTime time = rows.getObject(i, LocalDateTime.class);
                return time == null ? null : time.toInstant(ZoneOffset.UTC).toEpochMilli();
              }
              : ResultSet::getString;
      case "BIT", "TINYINT", "SMALLINT", "INT" ->
          (rows, i) -> {
            long n = rows.getLong(i);
            return rows.wasNull() ? null : (Object) n;
          };
      case "BIGINT" ->
          (rows, i) -> {
            long n = rows.getLong(i);
            // (past what a JavaScript number holds: exact, as text)
            return rows.wasNull()
                ? null
                : Math.abs((double) n) <= Numbers.MAX_SAFE ? (Object) n : Long.toString(n);
          };
      case "FLOAT" ->
          (rows, i) -> {
            double n = rows.getDouble(i);
            return rows.wasNull() ? null : Numbers.number(n);
          };
      // (0.1 as written, not the nearest double to the nearest float)
      case "REAL" ->
          (rows, i) -> {
            float n = rows.getFloat(i);
            return rows.wasNull() ? null : Numbers.number(Double.parseDouble(Float.toString(n)));
          };
      case "DECIMAL", "NUMERIC", "MONEY", "SMALLMONEY" ->
          (rows, i) -> {
            BigDecimal n = rows.getBigDecimal(i);
            return n == null
                ? null
                : column.design().equals("number")
                    ? Numbers.number(n.doubleValue())
                    : n.toPlainString();
          };
      case "VECTOR" -> MssqlDialect::numbers;
      default -> ResultSet::getString;
    };
  }

  /** The numbers of a vector as JSON, in as many digits as the server writes of them. */
  private static Object numbers(ResultSet rows, int i) throws SQLException {
    Object value = rows.getObject(i);
    if (!(value instanceof byte[] bytes)) {
      return value == null ? null : value.toString();
    }
    ByteBuffer list = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).position(VECTOR_HEAD);
    StringBuilder out = new StringBuilder("[");
    while (list.hasRemaining()) {
      BigDecimal exact = new BigDecimal((double) list.getFloat());
      out.append(out.length() > 1 ? "," : "")
          .append(JsValues.number(exact.round(FLOAT_DIGITS).doubleValue()));
    }
    return out.append(']').toString();
  }

  private static Object point(ResultSet rows, int i) throws SQLException {
    byte[] bytes = rows.getBytes(i);
    if (bytes == null) {
      return null;
    }
    ByteBuffer point = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    return List.of(Numbers.number(point.getDouble(14)), Numbers.number(point.getDouble(6)));
  }

  // ── Errors ────────────────────────────────────────────────────────────────

  /**
   * A deadlock, a value that does not convert, a trigger with THROW or ROLLBACK, any error under
   * XACT_ABORT: only the server knows whether the transaction is still there.
   */
  @Override
  boolean over(Connection connection, SQLException e) {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("SELECT XACT_STATE()")) {
      return !result.next() || result.getInt(1) != 1;
    } catch (SQLException gone) {
      return true;
    }
  }

  /**
   * What a trigger said with THROW or RAISERROR, that it took back the transaction without a word, or
   * a CHECK. (The driver gives the first error of a statement: the one of the trigger comes before
   * the server's own about the end of the transaction.)
   */
  @Override
  String rule(SQLException e) {
    int code = e.getErrorCode();
    return code >= USER_ERROR
            || code == 3609
            || code == 3616
            || code == 547 && String.valueOf(e.getMessage()).contains("CHECK constraint \"")
        ? e.getMessage()
        : null;
  }

  @Override
  RuntimeException refused(Sql sql, SQLException e) {
    String message = String.valueOf(e.getMessage());
    int code = e.getErrorCode();
    if (sql.text().contains("REGEXP_LIKE(")) {
      if (code == 195) {
        return RequestException.invalidQuery(
            "", "This pattern ($regex) needs SQL Server 2025: before, only what LIKE can say is there");
      }
      if (code >= 19300 && code < 19400) {
        return RequestException.invalidQuery("", "Invalid pattern ($regex): " + message);
      }
    }
    return switch (code) {
      case 2601, 2627 -> {
        Matcher name = UNIQUE.matcher(message);
        // (the server makes up a name for a primary key that has none)
        String key =
            message.contains("PRIMARY KEY constraint")
                ? "PRIMARY"
                : name.find() ? name.group(1) : null;
        yield new ConstraintViolation(
            ConstraintViolation.Kind.UNIQUE, key, List.of(), null, e);
      }
      case 547 -> foreign(sql, message, e);
      case 1205 -> RequestException.busy("DEADLOCK", message);
      case 1222 -> RequestException.busy("LOCK_TIMEOUT", message);
      case 3960 -> RequestException.busy("SERIALIZATION_FAILURE", message);
      case 220, 232, 8115 -> RequestException.invalidQuery("", RequestException.OUT_OF_RANGE);
      case 515 -> {
        Matcher column = NULL_INTO.matcher(message);
        yield RequestException.invalidQuery(column.find() ? column.group(1) : "", message);
      }
      case 1946 -> RequestException.invalidQuery("", "Value too long for a key");
      case 2628, 8152 -> RequestException.invalidQuery("", "Value too long: " + message);
      case 241, 242 -> RequestException.invalidQuery("", "Invalid date or time: " + message);
      case 8003, 10738 ->
          RequestException.invalidQuery(
              "",
              "Too many values in one statement: SQL Server takes at most 2,100 parameters");
      case 7601 ->
          RequestException.unsupported(
              "$search",
              "The full-text index of a table is missing: schema sync (asc db sync) makes it");
      case 7609 ->
          RequestException.unsupported(
              "$search", "Full-Text Search is not installed on this SQL Server");
      case 42241 ->
          RequestException.invalidQuery(
              "", "Invalid vector: a value is beyond the 32-bit float range");
      case 13670 ->
          RequestException.invalidQuery("", "Invalid vector: every value must be a finite number");
      case 8102 -> RequestException.invalidQuery("", message);
      case 245, 8114, 13609, 42204 -> RequestException.invalidQuery("", "Invalid value: " + message);
      default -> new DatabaseException(sql, e);
    };
  }

  private static RuntimeException foreign(Sql sql, String message, SQLException e) {
    if (message.contains("REFERENCE constraint")) {
      Matcher by = REFERRING.matcher(message);
      return new ConstraintViolation(
          ConstraintViolation.Kind.STILL_REFERENCED,
          null,
          List.of(),
          by.find() ? by.group(1) : null,
          e);
    }
    Matcher name = FOREIGN.matcher(message);
    return message.contains("FOREIGN KEY")
        ? new ConstraintViolation(
            ConstraintViolation.Kind.MISSING_TARGET,
            name.find() ? name.group(1) : null,
            List.of(),
            null,
            e)
        : new DatabaseException(sql, e);
  }
}
