package dev.atscript.db;

import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * What one database does its own way: some pieces of statements, how parameters are given to it, how
 * its answers are read and what its errors mean. The rest of a statement is the same for all.
 */
abstract class Dialect {
  /** The database a table layout is for; null for PostgreSQL. */
  static Dialect of(String name) {
    if (name == null) {
      return PostgresDialect.INSTANCE;
    }
    if (name.equals("sqlite")) {
      return SqliteDialect.INSTANCE;
    }
    throw new IllegalArgumentException("Unknown database: " + name);
  }

  /** The dialect of a database, by the name its driver gives it. */
  static Dialect ofProduct(String name) {
    if (name.equals("PostgreSQL")) {
      return PostgresDialect.INSTANCE;
    }
    if (name.equals("SQLite")) {
      return SqliteDialect.INSTANCE;
    }
    throw new IllegalArgumentException("Unsupported database: " + name);
  }

  // ── Connections ───────────────────────────────────────────────────────────

  /**
   * Makes a connection ready for statements, each time one is to be used.
   *
   * @param own whether its transactions are begun by {@link #begin}
   */
  void ready(Connection connection, boolean own) throws SQLException {}

  void begin(Connection connection) throws SQLException {
    connection.setAutoCommit(false);
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  /**
   * The size of the whole numbers a type holds, when the database refuses to compare it with larger
   * ones; 0 for other types.
   */
  abstract int integerBits(String sqlType);

  /** A value as a column is compared with it, or keeps it. */
  Object param(AtColumn column, Object value) {
    return value;
  }

  /** That a column holds one of some values, however many they are. */
  abstract Sql oneOf(AtColumn column, List<Object> values);

  /** That a text matches a regular expression with these flags. */
  abstract Sql matches(String text, String source, String flags);

  /** The digits of a whole number. */
  abstract String digits(String number);

  // ── Orders ────────────────────────────────────────────────────────────────

  /** Whether NULL is ordered after every value. */
  abstract boolean nullsLargest();

  /** What to say after a key of an order for its rows without a value to come first, or last. */
  final String nulls(boolean descending, boolean first) {
    // (nothing where they are by themselves: naming that order would keep an index unused)
    return first == (descending == nullsLargest()) ? "" : first ? " NULLS FIRST" : " NULLS LAST";
  }

  /** Before an OFFSET, where nothing limits the rows. */
  abstract String unlimited();

  // ── Totals ────────────────────────────────────────────────────────────────

  abstract String floating(String expression);

  /** The least or greatest of a column. */
  abstract String extreme(boolean least, boolean yesOrNo, String column);

  /** Any value of a column that is the same in a whole group; {@code held} may be null. */
  abstract String any(String column, AtColumn held);

  /** The number of different combinations; one with a missing value is none. */
  final String countDistinct(List<String> columns) {
    return "COUNT(DISTINCT CASE WHEN "
        + columns.stream().map(name -> name + " IS NOT NULL").collect(Collectors.joining(" AND "))
        + " THEN " + together(columns) + " END)";
  }

  /** Several values as one. */
  abstract String together(List<String> columns);

  /**
   * The first day of the bucket in its time zone ({@code 2024-02-26}), or the hour. The zone, whose
   * characters are checked, is written into the text: with a parameter the groups would not be those
   * of the column.
   */
  abstract String bucket(String column, Bucket bucket);

  // ── Places ────────────────────────────────────────────────────────────────

  /** The meters between a column and a point. */
  abstract Sql distance(String column, Point point);

  /** That a column is within some meters of a point. */
  abstract Sql within(String column, Point point, double meters);

  /**
   * A condition the database looks up in an index, which all rows within some meters meet, and maybe
   * others; {@link Sql#ALWAYS} for none.
   */
  abstract Sql around(String column, Point point, double meters);

  // ── Searches ──────────────────────────────────────────────────────────────

  /** A full-text index of a table layout. */
  abstract SearchIndex searchIndex(Map<String, Object> raw, AtTable table);

  /** Whether rows can be found by what they mean. */
  abstract boolean vectors();

  // ── Writes ────────────────────────────────────────────────────────────────

  /** What tells a row of a table without a primary key. */
  abstract String rowId();

  /** Whether one statement may insert several rows, with {@code DEFAULT} for what one leaves out. */
  abstract boolean insertsRows();

  /** After a statement that reads a row which is to stay as it is until the transaction ends. */
  abstract String locked();

  /** Whether points may be of a type of the database, and not JSON. */
  abstract boolean points();

  /** Whether the database tells which foreign key leads nowhere. */
  abstract boolean namesKeys();

  // ── Values ────────────────────────────────────────────────────────────────

  /** Reads one cell of the row a result is at; null for NULL. */
  interface Reader {
    Object read(ResultSet result, int column) throws SQLException;
  }

  abstract void bind(PreparedStatement statement, int at, Object param) throws SQLException;

  /** What reads the values of column {@code at} of a result, which holds those of {@code column}. */
  abstract Reader reader(ResultSetMetaData result, int at, AtColumn column) throws SQLException;

  /**
   * What an error means: a value of the request the database cannot read is the client's fault,
   * anything else is not.
   */
  abstract RuntimeException refused(Sql sql, SQLException e);

  /** Half a character cannot be stored: the replacement character is, as Node does it. */
  static String wellFormed(String text) {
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
}
