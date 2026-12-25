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
    if (name.equals("mysql")) {
      return MysqlDialect.INSTANCE;
    }
    if (name.equals("mongodb")) {
      return MongoDialect.INSTANCE;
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
    if (name.equals("MySQL") || name.equals("MariaDB")) {
      return MysqlDialect.INSTANCE;
    }
    throw new IllegalArgumentException("Unsupported database: " + name);
  }

  /** Whether rows are documents: an object is a field too, beside those in it. */
  boolean documents() {
    return false;
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** A statement with names in double quotes as the database reads it. */
  String text(String sql) {
    return sql;
  }

  // ── Connections ───────────────────────────────────────────────────────────

  /** Looks at the first connection of a database. */
  void first(Connection connection) throws SQLException {}

  /**
   * Makes a connection ready for statements, each time one is to be used.
   *
   * @param own whether its transactions are begun by {@link #begin}
   */
  void ready(Connection connection, boolean own) throws SQLException {}

  void begin(Connection connection) throws SQLException {
    connection.setAutoCommit(false);
  }

  /**
   * Whether the database took back the whole transaction with this error, and would store what follows
   * without what came before.
   */
  boolean over(Connection connection, SQLException e) throws SQLException {
    return false;
  }

  /** Refuses the COMMIT to come, where the database would store nothing and not say so. */
  void committing(Connection connection) throws SQLException {}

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

  /** What a stored value is counted up by, or multiplied with. */
  Object operand(AtColumn column, Object value) {
    return param(column, value);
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

  /** A key of an order, with its rows without a value first or last. */
  final String order(String key, boolean descending, boolean first) {
    return order(key, key, descending, first);
  }

  /** @param value what the key stands for, where it is the name of a total: for use within an expression */
  String order(String key, String value, boolean descending, boolean first) {
    // (nothing is said where they are by themselves: naming that order would keep an index unused)
    return key + (descending ? " DESC" : " ASC")
        + (first == (descending == nullsLargest()) ? "" : first ? " NULLS FIRST" : " NULLS LAST");
  }

  /** Before an OFFSET, where nothing limits the rows. */
  abstract String unlimited();

  // ── Totals ────────────────────────────────────────────────────────────────

  /** Whether a function may have a condition: {@code FILTER (WHERE …)}. */
  boolean filters() {
    return true;
  }

  /** What a computed column is called in the database. */
  String alias(String name) {
    return name;
  }

  /** Whether a condition on groups has to name a bucket, not to say it again. */
  boolean namesBuckets() {
    return false;
  }

  abstract String floating(String expression);

  /** The least or greatest of a column. */
  abstract String extreme(boolean least, boolean yesOrNo, String column);

  /** Any value of a column that is the same in a whole group; {@code held} may be null. */
  abstract String any(String column, AtColumn held);

  /** The number of different combinations; one with a missing value is none. */
  String countDistinct(List<String> columns) {
    return "COUNT(DISTINCT CASE WHEN "
        + columns.stream().map(name -> name + " IS NOT NULL").collect(Collectors.joining(" AND "))
        + " THEN " + together(columns) + " END)";
  }

  /** Several values as one. */
  String together(List<String> columns) {
    throw new UnsupportedOperationException();
  }

  /**
   * The first day of the bucket in its time zone ({@code 2024-02-26}), or the hour. The zone, whose
   * characters are checked, is written into the text: with a parameter the groups would not be those
   * of the column.
   */
  abstract String bucket(String column, Bucket bucket);

  /** Refuses a zone the database cannot reckon with and would not say so. */
  void checkZone(Database database, String zone) {}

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

  /** The rest of an insert of rows that leave out every column. */
  String noColumns(int rows) {
    return " (" + rowId() + ") VALUES (NULL)";
  }

  /** Whether a write gives columns of the rows it wrote: {@code RETURNING}. */
  boolean returnsRows() {
    return true;
  }

  /** Whether a write may have a {@code LIMIT}, but no query of its own table. */
  boolean limitsWrites() {
    return false;
  }

  /** After a statement that reads a row which is to stay as it is until the transaction ends. */
  abstract String locked();

  /** Whether the database may have a type for places. */
  boolean places() {
    return true;
  }

  /**
   * A point for a column that really has that type; null when it is no type for places, and points
   * are JSON.
   */
  Object place(String columnType, double lng, double lat) {
    return null;
  }

  /** Whether the database tells which foreign key leads nowhere. */
  abstract boolean namesKeys();

  /** Whether texts are equal only if they are the same to the letter, unless a column says else. */
  boolean exactTexts() {
    return true;
  }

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

  /** What a trigger or a CHECK said when it refused a write, or null when it was none. */
  String rule(SQLException e) {
    return null;
  }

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
