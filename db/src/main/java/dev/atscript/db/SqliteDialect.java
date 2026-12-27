package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.math.RoundingMode;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.sqlite.SQLiteException;

/**
 * SQLite. Lists and objects are JSON texts, yes and no are 1 and 0, and a number is a floating one
 * unless its column is for whole ones of 64 bits.
 */
final class SqliteDialect extends Dialect {
  static final SqliteDialect INSTANCE = new SqliteDialect();

  /** The digits of a sum that a floating number holds exactly: 0.1 and 0.2 are 0.3. */
  private static final MathContext SUM = new MathContext(15, RoundingMode.HALF_UP);

  /** The characters a pattern may take literally by a backslash. */
  private static final String LITERAL = ".^$()[]{}|/+*?-\\";

  private static final String UNSUPPORTED = "()[]{}|*+?";

  /** Twice the radius of the earth, in meters. */
  private static final String DIAMETER = "12742000.0";

  /** What a rule says, inside of the words of the driver. */
  private static final Pattern OWN = Pattern.compile("(?s)\\[\\w+]\\s.*? \\((.*)\\)");

  private static final Pattern UNIQUE = Pattern.compile("UNIQUE constraint failed: ([^)]+)");

  private SqliteDialect() {}

  @Override
  String emptyValues() {
    return "unknown";
  }

  // ── Connections ───────────────────────────────────────────────────────────

  @Override
  void ready(Connection connection, boolean own) throws SQLException {
    SqliteConnections.ready(connection, own);
  }

  @Override
  void begin(Connection connection) throws SQLException {
    SqliteConnections.begin(connection);
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  /** (any number is compared with any other one) */
  @Override
  int integerBits(String sqlType) {
    return 0;
  }

  /** (a text is no number for the database where nothing says that it is one: in a sum) */
  @Override
  Object param(AtColumn column, Object value) {
    if (column.encrypted() || column.storage() == AtColumn.Storage.JSON) {
      return value;
    }
    return switch (column.design()) {
      case "long" -> {
        String exact = Numbers.longText(value);
        yield exact == null ? number(value) : new BigInteger(exact);
      }
      case "decimal" -> number(value);
      // (a number in a column for text: the database would keep it as "5.0")
      case "union" -> value instanceof Number n ? JsValues.number(n.doubleValue()) : value;
      default -> value;
    };
  }

  private static Object number(Object value) {
    if (!(value instanceof String text)) {
      return value;
    }
    double n = Numbers.isDecimalText(text) ? Numbers.ofJs(text) : Double.NaN;
    return Double.isFinite(n) ? (Object) n : text;
  }

  /** (one text with all of them: the same statement for any number of values) */
  @Override
  Sql oneOf(AtColumn column, List<Object> values) {
    return new Sql(
        Sql.quote(column.name()) + " IN (SELECT value FROM json_each(?))",
        List.of(new Sql.Array(values)));
  }

  @Override
  Sql matches(AtColumn column, String text, String source, String flags) {
    return new Sql(
        text + " LIKE ? ESCAPE '\\'" + (flags.contains("i") ? " COLLATE NOCASE" : ""),
        List.of(like(source, "SQLite", "")));
  }

  /**
   * The pattern of LIKE for a regular expression of plain characters, dots and ends.
   *
   * @param more characters that mean something to LIKE in this database only
   */
  static String like(String pattern, String database, String more) {
    boolean start = pattern.startsWith("^");
    int last = pattern.length() - 1;
    int slashes = 0;
    while (slashes < last && pattern.charAt(last - 1 - slashes) == '\\') {
      slashes++;
    }
    boolean end = last >= 0 && pattern.charAt(last) == '$' && slashes % 2 == 0;
    StringBuilder out = new StringBuilder(start ? "" : "%");
    for (int i = start ? 1 : 0; i < (end ? last : last + 1); i++) {
      char c = pattern.charAt(i);
      if (c == '\\') {
        if (i == last) {
          throw pattern("Trailing backslash in regex pattern: " + pattern);
        }
        c = pattern.charAt(++i);
        if (LITERAL.indexOf(c) < 0) {
          throw pattern(
              "Unsupported regex escape '\\" + c + "' in pattern '" + pattern
                  + "' — only literal-meaning escapes are supported by the " + database
                  + " LIKE translation");
        }
        literal(c, more, out);
      } else if (c == '.') {
        boolean any = i < last && pattern.charAt(i + 1) == '*';
        out.append(any ? '%' : '_');
        i += any ? 1 : 0;
      } else if (UNSUPPORTED.indexOf(c) >= 0) {
        throw pattern(
            "Unsupported regex feature '" + c + "' in pattern '" + pattern
                + "' — only anchors, '.', '.*', and escaped literals are supported by the "
                + database + " LIKE translation");
      } else {
        literal(c, more, out);
      }
    }
    return out.append(end ? "" : "%").toString();
  }

  private static void literal(char c, String more, StringBuilder out) {
    out.append(c == '%' || c == '_' || c == '\\' || more.indexOf(c) >= 0 ? "\\" : "").append(c);
  }

  private static RequestException pattern(String message) {
    return RequestException.invalidQuery("", message);
  }

  @Override
  String digits(String number) {
    return "CAST(CAST(" + number + " AS INTEGER) AS TEXT)";
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  @Override
  boolean nullsLargest() {
    return false;
  }

  @Override
  String unlimited() {
    return " LIMIT -1";
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  @Override
  String floating(String expression) {
    return "CAST(" + expression + " AS REAL)";
  }

  @Override
  String extreme(boolean least, boolean yesOrNo, String column) {
    return (least ? "MIN(" : "MAX(") + column + ")";
  }

  @Override
  String any(String column, AtColumn held) {
    String any = "MIN(" + column + ")";
    return held != null && held.design().equals("decimal") ? floating(any) : any;
  }

  @Override
  String together(List<String> columns) {
    return "json_array(" + String.join(", ", columns) + ")";
  }

  @Override
  String bucket(String column, Bucket bucket) {
    return SqliteConnections.BUCKET + "(" + column + ", '" + bucket.unit() + " " + bucket.zone()
        + " " + bucket.weekStart() + "')";
  }

  // ── Places ────────────────────────────────────────────────────────────────

  @Override
  Sql distance(String column, Point point) {
    String lat = "radians(json_extract(" + column + ", '$[1]'))";
    String lng = "radians(json_extract(" + column + ", '$[0]'))";
    // (at most 1: a rounded sum may be more, which has no arcsine)
    return new Sql(
        DIAMETER + " * asin(min(1.0, sqrt(pow(sin((" + lat + " - radians(?)) / 2.0), 2)"
            + " + cos(radians(?)) * cos(" + lat + ") * pow(sin((" + lng
            + " - radians(?)) / 2.0), 2))))",
        List.of(point.lat(), point.lat(), point.lng()));
  }

  @Override
  Sql within(String column, Point point, double meters) {
    Sql distance = distance(column, point);
    List<Object> params = new ArrayList<>(distance.params());
    params.add(meters);
    return new Sql(distance.text() + " <= ?", params);
  }

  /** (places have no index) */
  @Override
  Sql around(String column, Point point, double meters) {
    return Sql.ALWAYS;
  }

  // ── Searches ──────────────────────────────────────────────────────────────

  @Override
  SearchIndex searchIndex(Map<String, Object> raw, AtTable table) {
    return new SqliteSearchIndex(raw, table);
  }

  /** (that takes an extension of the database) */
  @Override
  boolean vectors(Database database) {
    return false;
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Override
  String rowId() {
    return "rowid";
  }

  /** (it has no word for a default, and tells the new rows in any order) */
  @Override
  boolean insertsRows() {
    return false;
  }

  /** (a transaction that writes is alone) */
  @Override
  String locked() {
    return "";
  }

  @Override
  boolean places() {
    return false;
  }

  @Override
  boolean namesKeys() {
    return false;
  }

  // ── Values ────────────────────────────────────────────────────────────────

  @Override
  void bind(PreparedStatement statement, int at, Object param) throws SQLException {
    if (param == null) {
      statement.setNull(at, Types.NULL);
    } else if (param instanceof BigInteger n) {
      statement.setLong(at, n.longValueExact());
    } else if (param instanceof Number n) {
      // (as other servers of the database write it: 5 in a column for texts is 5.0)
      statement.setDouble(at, n.doubleValue());
    } else if (param instanceof Boolean yes) {
      statement.setInt(at, yes ? 1 : 0);
    } else if (param instanceof Sql.Array array) {
      statement.setString(at, array(array.values()));
    } else {
      statement.setString(
          at,
          param instanceof List || param instanceof Map
              ? AtJson.write(param)
              : wellFormed(param.toString()));
    }
  }

  private static String array(List<Object> values) {
    StringBuilder out = new StringBuilder("[");
    for (Object value : values) {
      out.append(out.length() > 1 ? "," : "");
      if (value instanceof Boolean yes) {
        out.append(yes ? 1 : 0);
      } else if (value instanceof BigInteger) {
        out.append(value);
      } else if (value instanceof Number n) {
        out.append(JsValues.number(n.doubleValue()));
      } else {
        out.append(AtJson.write(value));
      }
    }
    return out.append(']').toString();
  }

  @Override
  Reader reader(ResultSetMetaData result, int at, AtColumn column) {
    boolean whole = column.design().equals("long");
    boolean sum = column.summed() && column.design().equals("decimal");
    boolean list = column.storage() == AtColumn.Storage.JSON;
    return (rows, i) -> {
      Object value = rows.getObject(i);
      if (value instanceof Double d) {
        return !Double.isFinite(d)
            ? null
            : sum ? new BigDecimal(d).round(SUM).doubleValue() : Numbers.number(d);
      }
      if (value instanceof Number n) {
        return whole ? (Object) n.longValue() : Numbers.number(n.longValue());
      }
      return list && value instanceof byte[] bytes ? vector(bytes) : value;
    };
  }

  /** A list of numbers as the extension for vectors keeps it, where another server has written it. */
  private static List<Object> vector(byte[] bytes) {
    ByteBuffer numbers = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder());
    List<Object> out = new ArrayList<>(bytes.length / Float.BYTES);
    while (numbers.remaining() >= Float.BYTES) {
      out.add(Numbers.number(numbers.getFloat()));
    }
    return out;
  }

  // ── Errors ────────────────────────────────────────────────────────────────

  /**
   * (a trigger does it with RAISE(ROLLBACK), and a full disk) The transaction begun to find out is there
   * for the ROLLBACK to come, which fails without one.
   */
  @Override
  boolean over(Connection connection, SQLException e) {
    try (Statement statement = connection.createStatement()) {
      statement.execute("BEGIN");
      return true;
    } catch (SQLException within) {
      return false;
    }
  }

  @Override
  String rule(SQLException e) {
    String code = e instanceof SQLiteException own ? own.getResultCode().name() : "";
    if (!code.equals("SQLITE_CONSTRAINT_CHECK") && !code.equals("SQLITE_CONSTRAINT_TRIGGER")) {
      return null;
    }
    String message = String.valueOf(e.getMessage());
    Matcher own = OWN.matcher(message);
    return own.matches() ? own.group(1) : message;
  }

  @Override
  RuntimeException refused(Sql sql, SQLException e) {
    String message = String.valueOf(e.getMessage());
    String code = e instanceof SQLiteException own ? own.getResultCode().name() : "";
    if (code.startsWith("SQLITE_BUSY")) {
      return RequestException.busy("LOCK_TIMEOUT", message);
    }
    if (message.contains("FOREIGN KEY constraint failed")) {
      return new ConstraintViolation(
          ConstraintViolation.Kind.MISSING_TARGET, null, List.of(), null, e);
    }
    Matcher unique = UNIQUE.matcher(message);
    if (unique.find()) {
      List<String> columns = new ArrayList<>();
      for (String column : unique.group(1).split(",")) {
        columns.add(column.trim().replaceFirst("^.*\\.", ""));
      }
      return new ConstraintViolation(
          ConstraintViolation.Kind.UNIQUE, null, columns, null, e);
    }
    if (code.equals("SQLITE_MISMATCH")) {
      return RequestException.invalidQuery("", RequestException.OUT_OF_RANGE);
    }
    return message.contains("(integer overflow)")
        ? RequestException.invalidQuery("$select", "Arithmetic overflow")
        : new DatabaseException(sql, e);
  }
}
