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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.sql.DataSource;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** PostgreSQL through JDBC. */
public final class JdbcDatabase implements Database {
  private static final Pattern INVALID_INPUT =
      Pattern.compile("invalid input syntax for type ([\\w ]+)");

  private final DataSource source;

  public JdbcDatabase(DataSource source) {
    this.source = source;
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

  private interface Work<R> {
    R from(ResultSet result) throws SQLException;
  }

  private <R> R run(Sql sql, Work<R> work) {
    try (Connection connection = source.getConnection();
        PreparedStatement statement = connection.prepareStatement(sql.text())) {
      int at = 1;
      for (Object param : sql.params()) {
        // (as text of no type: the database reads it as the type of what it is compared with)
        if (param == null) {
          statement.setNull(at++, Types.OTHER);
        } else {
          statement.setObject(at++, text(param), Types.OTHER);
        }
      }
      try (ResultSet result = statement.executeQuery()) {
        return work.from(result);
      }
    } catch (SQLException e) {
      throw refused(sql, e);
    }
  }

  private static String text(Object param) {
    return param instanceof List ? AtJson.write(param) : JsValues.string(param);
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

  /** A value of the request the database cannot read is the client's fault, anything else is not. */
  private static RuntimeException refused(Sql sql, SQLException e) {
    ServerErrorMessage server = e instanceof PSQLException pg ? pg.getServerErrorMessage() : null;
    String message = server == null ? String.valueOf(e.getMessage()) : server.getMessage();
    String told =
        switch (String.valueOf(e.getSQLState())) {
          case "22003" -> "Numeric value out of range";
          case "22P02" -> {
            Matcher type = INVALID_INPUT.matcher(message);
            yield type.find() ? "Invalid " + type.group(1) : "Invalid input value";
          }
          case "22001" -> "Value too long: " + message;
          case "22021" -> "Invalid text: " + message;
          case "2201B" -> "Invalid pattern ($regex): " + message;
          default -> null;
        };
    return told == null ? new DatabaseException(sql, e) : RequestException.invalidQuery("", told);
  }
}
