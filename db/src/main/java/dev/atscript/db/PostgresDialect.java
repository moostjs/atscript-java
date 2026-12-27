package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.db.VectorSearch.Metric;
import dev.atscript.internal.JsValues;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.postgresql.core.BaseConnection;
import org.postgresql.core.TransactionState;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.postgresql.util.ServerErrorMessage;

/** PostgreSQL, with PostGIS for places. */
final class PostgresDialect extends Dialect {
  static final PostgresDialect INSTANCE = new PostgresDialect();

  /** The types whose values have a least one, so that MIN can tell any of equal ones. */
  private static final Pattern ORDERED =
      Pattern.compile(
          "(?:smallint|int2|integer|int|int4|bigint|int8|real|float4|double precision|float8"
              + "|numeric|decimal|money|text|varchar|character varying|char|character|bpchar|date"
              + "|time|timetz|timestamp|timestamptz|interval)\\b.*");

  /** Times a calendar is reckoned with; others are in no bucket. */
  private static final String FROM_TIME = "86400000";
  private static final String TO_TIME = "32503680000000";

  private static final String POINT = "ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography";

  /** The database rounds a distance it tells, but not one it looks up: a millimeter is enough. */
  private static final double ROUNDED = 0.001;

  private static final Pattern UNKNOWN_ZONE =
      Pattern.compile("time zone \"([^\"]*)\" not recognized");
  private static final Pattern INVALID_INPUT =
      Pattern.compile("invalid input syntax for type ([\\w ]+)");
  private static final Pattern KEY = Pattern.compile("Key \\(([^)]+)\\)=");
  private static final Pattern REFERENCED =
      Pattern.compile("is still referenced from table \"([^\"]+)\"");

  private PostgresDialect() {}

  @Override
  String emptyValues() {
    return "unknown-last";
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  @Override
  int integerBits(String sqlType) {
    return switch (sqlType) {
      case "SMALLINT", "INT2", "SMALLSERIAL" -> 16;
      case "INTEGER", "INT", "INT4", "SERIAL" -> 32;
      case "BIGINT", "INT8", "BIGSERIAL" -> 64;
      default -> 0;
    };
  }

  /** (one array: the same statement for any number of values) */
  @Override
  Sql oneOf(AtColumn column, List<Object> values) {
    return new Sql(
        Sql.quote(column.name()) + " = ANY(" + column.arrayPlaceholder() + ")",
        List.of(new Sql.Array(values)));
  }

  @Override
  Sql matches(AtColumn column, String text, String source, String flags) {
    return new Sql(text + (flags.contains("i") ? " ~* ?" : " ~ ?"), List.of(source));
  }

  @Override
  String digits(String number) {
    return "CAST(CAST(" + number + " AS BIGINT) AS TEXT)";
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  @Override
  boolean nullsLargest() {
    return true;
  }

  @Override
  String unlimited() {
    return " LIMIT ALL";
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  @Override
  String floating(String expression) {
    return "CAST(" + expression + " AS DOUBLE PRECISION)";
  }

  @Override
  String extreme(boolean least, boolean yesOrNo, String column) {
    return (yesOrNo ? least ? "BOOL_AND" : "BOOL_OR" : least ? "MIN" : "MAX") + "(" + column + ")";
  }

  @Override
  String any(String column, AtColumn held) {
    String type = held == null ? "" : held.sqlType().trim().toLowerCase(Locale.ROOT);
    if (type.startsWith("bool") && !type.endsWith("[]")) {
      return "BOOL_AND(" + column + ")";
    }
    return type.endsWith("[]") || ORDERED.matcher(type).matches()
        ? "MIN(" + column + ")"
        : "(ARRAY_AGG(" + column + "))[1]";
  }

  @Override
  String together(List<String> columns) {
    return "(" + String.join(", ", columns) + ")";
  }

  @Override
  String bucket(String column, Bucket bucket) {
    String time =
        "(to_timestamp(" + column + "::double precision / 1000) AT TIME ZONE '" + bucket.zone() + "')";
    String day = time + "::date";
    String start =
        switch (bucket.unit()) {
          case "hour" -> time;
          case "day" -> day;
          case "week" ->
              "(" + day + " - ((EXTRACT(ISODOW FROM " + day + ")::int - " + bucket.weekStart()
                  + " + 7) % 7))";
          case "month", "quarter", "year" ->
              "date_trunc('" + bucket.unit() + "', " + day + "::timestamp)";
          default -> throw new IllegalArgumentException("Unknown unit: " + bucket.unit());
        };
    String format = bucket.unit().equals("hour") ? "YYYY-MM-DD\"T\"HH24\":00\"" : "YYYY-MM-DD";
    return "CASE WHEN " + column + " >= " + FROM_TIME + " AND " + column + " < " + TO_TIME
        + " THEN to_char(" + start + "::timestamp, '" + format + "') END";
  }

  // ── Places ────────────────────────────────────────────────────────────────

  @Override
  Sql distance(String column, Point point) {
    return new Sql("ST_Distance(" + column + ", " + POINT + ")", List.of(point.lng(), point.lat()));
  }

  @Override
  Sql within(String column, Point point, double meters) {
    return new Sql(
        "ST_DWithin(" + column + ", " + POINT + ", ?)",
        List.of(point.lng(), point.lat(), meters));
  }

  @Override
  Sql around(String column, Point point, double meters) {
    return within(column, point, meters + ROUNDED);
  }

  // ── Searches ──────────────────────────────────────────────────────────────

  @Override
  SearchIndex searchIndex(Map<String, Object> raw, AtTable table) {
    return new PostgresSearchIndex(raw, table);
  }

  @Override
  boolean vectors(Database database) {
    return true;
  }

  @Override
  String apart(String column, Metric metric, int size) {
    String operator =
        switch (metric) {
          case COSINE -> "<=>";
          case EUCLIDEAN -> "<->";
          case DOT_PRODUCT -> "<#>";
        };
    return column + " " + operator + " ?::vector";
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Override
  String rowId() {
    return "ctid";
  }

  @Override
  boolean insertsRows() {
    return true;
  }

  @Override
  String locked() {
    return " FOR UPDATE";
  }

  @Override
  String noColumns(int rows) {
    return " SELECT FROM generate_series(1, " + rows + ")";
  }

  @Override
  Object place(String columnType, double lng, double lat) {
    return columnType.endsWith("geography")
        ? "SRID=4326;POINT(" + JsValues.number(lng) + " " + JsValues.number(lat) + ")"
        : null;
  }

  @Override
  boolean namesKeys() {
    return true;
  }

  // ── Values ────────────────────────────────────────────────────────────────

  @Override
  void bind(PreparedStatement statement, int at, Object param) throws SQLException {
    // (as text of no type: the database reads it as the type of what it is compared with)
    if (param == null) {
      statement.setNull(at, Types.OTHER);
    } else {
      statement.setObject(at, text(param), Types.OTHER);
    }
  }

  private static String text(Object param) {
    if (param instanceof Sql.Array array) {
      StringBuilder out = new StringBuilder("{");
      for (Object value : array.values()) {
        String text = text(value).replace("\\", "\\\\").replace("\"", "\\\"");
        out.append(out.length() > 1 ? "," : "").append('"').append(text).append('"');
      }
      return out.append('}').toString();
    }
    return param instanceof List ? AtJson.write(param) : wellFormed(JsValues.string(param));
  }

  @Override
  Reader reader(ResultSetMetaData result, int at, AtColumn column) throws SQLException {
    return reader(result.getColumnTypeName(at));
  }

  private static Reader reader(String type) {
    return switch (type) {
      case "bool" -> (result, i) -> known(result, result.getBoolean(i));
      case "int2", "int4", "smallserial", "serial" ->
          (result, i) -> known(result, result.getLong(i));
      case "int8", "bigserial" ->
          (result, i) -> {
            long n = result.getLong(i);
            // (past what a JavaScript number holds: exact, as text)
            return known(result, Math.abs((double) n) <= Numbers.MAX_SAFE ? (Object) n : "" + n);
          };
      case "float8" -> (result, i) -> known(result, number(result.getDouble(i)));
      // (0.1 as written, not the nearest double to the nearest float)
      case "float4" ->
          (result, i) -> known(result, number(Double.parseDouble("" + result.getFloat(i))));
      case "numeric" -> (result, i) -> decimal(result, i);
      case "json", "jsonb" ->
          (result, i) -> {
            String json = result.getString(i);
            return json == null ? null : AtJson.parse(json);
          };
      case "timestamptz" ->
          (result, i) -> {
            Timestamp time = result.getTimestamp(i);
            return time == null ? null : time.getTime();
          };
      case "timestamp" ->
          (result, i) -> {
            LocalDateTime time = result.getObject(i, LocalDateTime.class);
            return time == null ? null : time.toInstant(ZoneOffset.UTC).toEpochMilli();
          };
      default -> ResultSet::getString;
    };
  }

  private static Object known(ResultSet result, Object value) throws SQLException {
    return result.wasNull() ? null : value;
  }

  /** JSON has no other numbers: these are null in it. */
  private static Object number(double d) {
    return Double.isFinite(d) ? Numbers.number(d) : null;
  }

  private static String decimal(ResultSet result, int i) throws SQLException {
    var n = result.getBigDecimal(i);
    return n == null ? null : n.toPlainString();
  }

  // ── Errors ────────────────────────────────────────────────────────────────

  /** A write that breaks a key, or null. */
  private static ConstraintViolation violation(SQLException e, ServerErrorMessage server) {
    boolean unique = "23505".equals(e.getSQLState());
    if (server == null || !unique && !"23503".equals(e.getSQLState())) {
      return null;
    }
    String detail = server.getDetail() == null ? String.valueOf(server.getMessage()) : server.getDetail();
    Matcher referenced = REFERENCED.matcher(detail);
    if (!unique && referenced.find()) {
      return new ConstraintViolation(
          ConstraintViolation.Kind.STILL_REFERENCED, null, List.of(), referenced.group(1), e);
    }
    Matcher key = KEY.matcher(detail);
    List<String> columns = new ArrayList<>();
    if (key.find()) {
      for (String column : key.group(1).split(",")) {
        columns.add(column.trim().replaceAll("^\"|\"$", ""));
      }
    }
    return new ConstraintViolation(
        unique ? ConstraintViolation.Kind.UNIQUE : ConstraintViolation.Kind.MISSING_TARGET,
        server.getConstraint(), columns, null, e);
  }

  /** (a trigger that gives its error a code of its own means that one) */
  /** (after an error the server answers a COMMIT with ROLLBACK, which the driver does not tell) */
  @Override
  void committing(Connection connection) throws SQLException {
    if (connection.unwrap(BaseConnection.class).getTransactionState() == TransactionState.FAILED) {
      throw new SQLException(
          "The transaction was not stored: an error in it was caught, and PostgreSQL undoes the whole "
              + "transaction after an error. Catch it outside of the transaction",
          PSQLState.IN_FAILED_SQL_TRANSACTION.getState());
    }
  }

  @Override
  String rule(SQLException e) {
    ServerErrorMessage server = e instanceof PSQLException pg ? pg.getServerErrorMessage() : null;
    return server != null && ("23514".equals(e.getSQLState()) || "P0001".equals(e.getSQLState()))
        ? server.getMessage()
        : null;
  }

  @Override
  RuntimeException refused(Sql sql, SQLException e) {
    ServerErrorMessage server = e instanceof PSQLException pg ? pg.getServerErrorMessage() : null;
    ConstraintViolation violation = violation(e, server);
    if (violation != null) {
      return violation;
    }
    String message = server == null ? String.valueOf(e.getMessage()) : server.getMessage();
    String busy =
        switch (String.valueOf(e.getSQLState())) {
          case "40P01" -> "DEADLOCK";
          case "55P03" -> "LOCK_TIMEOUT";
          case "40001" -> "SERIALIZATION_FAILURE";
          default -> null;
        };
    if (busy != null) {
      return RequestException.busy(busy, message);
    }
    if (("42883".equals(e.getSQLState()) || "42704".equals(e.getSQLState()))
        && sql.text().contains(POINT)) {
      return RequestException.noPlaces(
          (sql.text().contains("ST_Distance(") ? "Geo search" : "$geoWithin")
              + " requires the PostGIS extension");
    }
    Matcher zone = UNKNOWN_ZONE.matcher(message);
    if ("22023".equals(e.getSQLState()) && zone.find()) {
      return RequestException.unavailable(
          "$select",
          "PostgreSQL does not recognize time zone \"" + zone.group(1)
              + "\" — update the server's time zone data",
          "BUCKET_TZ_UNAVAILABLE");
    }
    String told =
        switch (String.valueOf(e.getSQLState())) {
          case "22003" -> RequestException.OUT_OF_RANGE;
          case "22P02" -> {
            Matcher type = INVALID_INPUT.matcher(message);
            yield type.find() ? "Invalid " + type.group(1) : "Invalid input value";
          }
          // (of a list of numbers to store: that of a search is not the client's)
          case "22000" ->
              message.contains("dimension") && !sql.text().contains(Ranking.DISTANCE)
                  ? "Invalid vector: " + message
                  : null;
          case "22001" -> "Value too long: " + message;
          case "22021" -> "Invalid text: " + message;
          case "2201B" -> "Invalid pattern ($regex): " + message;
          default -> null;
        };
    return told == null ? new DatabaseException(sql, e) : RequestException.invalidQuery("", told);
  }
}
