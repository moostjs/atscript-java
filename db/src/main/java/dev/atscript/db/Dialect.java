package dev.atscript.db;

import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.db.VectorSearch.Metric;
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
    if (name.equals("mssql")) {
      return MssqlDialect.INSTANCE;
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
    if (name.equals("Microsoft SQL Server")) {
      return MssqlDialect.INSTANCE;
    }
    throw new IllegalArgumentException("Unsupported database: " + name);
  }

  /** Whether rows are documents: an object is a field too, beside those in it. */
  boolean documents() {
    return false;
  }

  /**
   * What an empty value is to a filter, for clients that filter rows they keep: {@code "unknown"} when
   * it meets no {@code $ne}, {@code $nin} and {@code $not}, {@code "unknown-last"} when it comes last in
   * an ascending order too, null when it is a value like others and comes first.
   */
  String emptyValues() {
    return null;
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

  /** Runs a statement that gives rows with these columns. */
  <R> R read(
      Sql sql, PreparedStatement statement, List<AtColumn> columns, JdbcDatabase.Work<R> work)
      throws SQLException {
    try (ResultSet result = statement.executeQuery()) {
      return work.from(result);
    }
  }

  /** Runs a write, and tells how many rows it wrote. */
  long write(PreparedStatement statement) throws SQLException {
    return statement.executeLargeUpdate();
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

  /** That an expression with the type of a column is one of the values of a filter, or none of them. */
  Sql in(AtColumn column, String expression, List<Object> values, boolean not) {
    StringBuilder text = new StringBuilder(expression).append(not ? " NOT IN (" : " IN (");
    for (int i = 0; i < values.size(); i++) {
      text.append(i > 0 ? ", " : "").append(column.placeholder(values.get(i)));
    }
    return new Sql(text.append(")").toString(), values);
  }

  /** Whether several values can be compared as one: {@code (a, b) IN (…)}. */
  boolean comparesRows() {
    return true;
  }

  /** The parameters a statement may have. */
  int maxParams() {
    return 60_000;
  }

  /** That a text of a column matches a regular expression with these flags. */
  abstract Sql matches(AtColumn column, String text, String source, String flags);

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

  /**
   * Ends a query with which of its rows are wanted.
   *
   * @param ordered whether it has an order
   * @param limit null for all
   * @param skip null for none
   */
  void page(StringBuilder text, List<Object> params, boolean ordered, Long limit, Long skip) {
    if (limit != null) {
      text.append(" LIMIT ?");
      params.add(limit);
    }
    if (skip != null) {
      text.append(limit == null ? unlimited() : "").append(" OFFSET ?");
      params.add(skip);
    }
  }

  /** Ends a query of a write with the number of its first rows that are wanted. */
  void first(StringBuilder text, List<Object> params, boolean ordered, long limit) {
    text.append(" LIMIT ").append(limit);
  }

  /** The one column of a query inside another one, whose name nobody asks for. */
  String unnamed(String expression) {
    return expression;
  }

  /** The order rows are numbered in; {@code orderBy} is empty where it does not matter. */
  String numberedBy(String orderBy) {
    return orderBy;
  }

  /** What a window for the first value says after its order. */
  String frame() {
    return "";
  }

  /** Whether a query inside another one may have an order that limits nothing. */
  boolean ordersInside() {
    return true;
  }

  // ── Totals ────────────────────────────────────────────────────────────────

  /** Whether a function may have a condition: {@code FILTER (WHERE …)}. */
  boolean filters() {
    return true;
  }

  /** A condition as a column. */
  Sql flag(Sql condition) {
    return Sql.join(List.of(condition), "", "(", ")");
  }

  /** That such a column is true. */
  String isSet(String flag) {
    return flag;
  }

  /**
   * A sum or an average.
   *
   * @param column whose values are added up; null for those of an expression
   */
  String total(String function, AtColumn column, String of) {
    return function + "(" + of + ")";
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
  abstract boolean vectors(Database database);

  /** How far a column is from a list of {@code size} numbers, which is the one parameter. */
  String apart(String column, Metric metric, int size) {
    throw new UnsupportedOperationException();
  }

  /** Whether rows that are equally near keep their order from one page to the next. */
  boolean keepsTies() {
    return true;
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  /** What tells a row of a table without a primary key. */
  abstract String rowId();

  /** Whether one statement may insert several rows, with {@code DEFAULT} for what one leaves out. */
  abstract boolean insertsRows();

  /** The rows one statement may insert; {@code empty} ones leave out every column. */
  int maxRows(boolean empty) {
    return Integer.MAX_VALUE;
  }

  /** Whether a column the database numbers takes a number of a client only when it is told so. */
  boolean guardsNumbers() {
    return false;
  }

  /** A value of a column in a list of rows. */
  String listed(AtColumn column) {
    return "?";
  }

  /** An insert into a table that gives such numbers itself. */
  String numbering(String table, String insert) {
    return insert;
  }

  /** The rest of an insert of rows that leave out every column. */
  String noColumns(int rows) {
    return " (" + rowId() + ") VALUES (NULL)";
  }

  /** Whether a write gives columns of the rows it wrote: {@code RETURNING}. */
  boolean returnsRows() {
    return true;
  }

  /**
   * A write that gives columns of the rows it wrote.
   *
   * @param at where in its text the names of the columns written end
   */
  Sql returning(Sql write, int at, List<AtColumn> columns) {
    return write.then(" RETURNING " + RowSql.names(columns));
  }

  /** Whether an insert may leave out the rows whose keys are taken. */
  boolean ignoresTaken() {
    return returnsRows();
  }

  /** Whether a write may be limited to one row. */
  boolean limitsWrites() {
    return false;
  }

  /** An {@code UPDATE} or {@code DELETE FROM} of one row at most, where that stands before the table. */
  String one(String verb) {
    return verb;
  }

  /** The same after its condition. */
  String lastOne() {
    return "";
  }

  /** Whether the condition of a write may read the table it writes to. */
  boolean readsWritten() {
    return true;
  }

  /** After a statement that reads a row which is to stay as it is until the transaction ends. */
  abstract String locked();

  /** The same after the name of the table. */
  String lockedTable() {
    return "";
  }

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

  /**
   * Whether the database looks after foreign keys itself, once a statement is through: rows that are
   * gone by then do not refer to anything.
   */
  boolean checksKeys() {
    return true;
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
