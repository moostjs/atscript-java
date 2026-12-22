package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.internal.JsValues;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** PostgreSQL through JDBC. */
public final class JdbcDatabase implements Database {
  private static final Pattern UNKNOWN_ZONE =
      Pattern.compile("time zone \"([^\"]*)\" not recognized");
  private static final Pattern INVALID_INPUT =
      Pattern.compile("invalid input syntax for type ([\\w ]+)");

  private static final Pattern KEY = Pattern.compile("Key \\(([^)]+)\\)=");
  private static final Pattern REFERENCED =
      Pattern.compile("is still referenced from table \"([^\"]+)\"");

  private final DataSource source;
  private final Transactions transactions;
  private final FieldCipher cipher;

  /** The connection of the transaction this thread is in, when they are this object's own. */
  private final ThreadLocal<Connection> open = new ThreadLocal<>();

  /** Transactions are this object's own. */
  public JdbcDatabase(DataSource source) {
    this(source, null);
  }

  /** {@code source} must give the connection of the transaction {@code transactions} has open. */
  public JdbcDatabase(DataSource source, Transactions transactions) {
    this(source, transactions, null);
  }

  /**
   * @param transactions null for transactions of this object's own
   * @param cipher for tables with {@code @db.encrypted} fields; may be null
   */
  public JdbcDatabase(DataSource source, Transactions transactions, FieldCipher cipher) {
    this.source = source;
    this.transactions = transactions;
    this.cipher = cipher;
  }

  @Override
  public FieldCipher cipher() {
    return cipher;
  }

  @Override
  public List<Object[]> select(Sql sql, List<AtColumn> columns) {
    return run(
        sql,
        result -> {
          Reader[] readers = new Reader[columns.size()];
          for (int i = 0; i < readers.length; i++) {
            readers[i] = reader(result.getMetaData().getColumnTypeName(i + 1));
          }
          List<Object[]> out = new ArrayList<>();
          while (result.next()) {
            Object[] cells = new Object[readers.length];
            for (int i = 0; i < cells.length; i++) {
              cells[i] = readers[i].read(result, i + 1);
            }
            out.add(cells);
          }
          return out;
        });
  }

  @Override
  public long count(Sql sql) {
    return run(
        sql,
        result -> {
          result.next();
          return result.getLong(1);
        });
  }

  @Override
  public long update(Sql sql) {
    return prepared(sql, PreparedStatement::executeLargeUpdate);
  }

  @Override
  public String columnType(AtTable table, AtColumn column) {
    String from = (table.schema() == null ? "" : Sql.quote(table.schema()) + ".");
    Sql none =
        new Sql(
            "SELECT " + Sql.quote(column.name()) + " FROM " + from + Sql.quote(table.name())
                + " LIMIT 0",
            List.of());
    return run(none, result -> result.getMetaData().getColumnTypeName(1));
  }

  @Override
  public <T> T transaction(Supplier<T> work) {
    if (transactions != null) {
      return transactions.run(work);
    }
    if (open.get() != null) {
      return work.get();
    }
    try (Connection connection = source.getConnection()) {
      boolean auto = connection.getAutoCommit();
      connection.setAutoCommit(false);
      open.set(connection);
      try {
        T out = work.get();
        connection.commit();
        return out;
      } catch (Throwable e) {
        connection.rollback();
        throw e;
      } finally {
        open.remove();
        connection.setAutoCommit(auto);
      }
    } catch (SQLException e) {
      throw refused(new Sql("COMMIT", List.of()), e);
    }
  }

  private interface Work<R> {
    R from(ResultSet result) throws SQLException;
  }

  private interface Run<R> {
    R with(PreparedStatement statement) throws SQLException;
  }

  private <R> R run(Sql sql, Work<R> work) {
    return prepared(
        sql,
        statement -> {
          try (ResultSet result = statement.executeQuery()) {
            return work.from(result);
          }
        });
  }

  private <R> R prepared(Sql sql, Run<R> run) {
    Connection own = open.get();
    try {
      if (own != null) {
        return prepared(own, sql, run);
      }
      try (Connection connection = source.getConnection()) {
        return prepared(connection, sql, run);
      }
    } catch (SQLException e) {
      throw refused(sql, e);
    }
  }

  private static <R> R prepared(Connection connection, Sql sql, Run<R> run) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql.text())) {
      int at = 1;
      for (Object param : sql.params()) {
        // (as text of no type: the database reads it as the type of what it is compared with)
        if (param == null) {
          statement.setNull(at++, Types.OTHER);
        } else {
          statement.setObject(at++, text(param), Types.OTHER);
        }
      }
      return run.with(statement);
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

  /** Half a character cannot be stored: the replacement character is, as Node does it. */
  private static String wellFormed(String text) {
    StringBuilder out = null;
    for (int i = 0; i < text.length(); i++) {
      if (!Character.isSurrogate(text.charAt(i))) {
        continue;
      }
      if (i + 1 < text.length() && Character.isSurrogatePair(text.charAt(i), text.charAt(i + 1))) {
        i++;
        continue;
      }
      out = out == null ? new StringBuilder(text) : out;
      out.setCharAt(i, '\uFFFD');
    }
    return out == null ? text : out.toString();
  }

  // ── Results ───────────────────────────────────────────────────────────────

  private interface Reader {
    Object read(ResultSet result, int column) throws SQLException;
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

  /** A value of the request the database cannot read is the client's fault, anything else is not. */
  private static RuntimeException refused(Sql sql, SQLException e) {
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
        && sql.text().contains(GeoSearch.Point.SQL)) {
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
