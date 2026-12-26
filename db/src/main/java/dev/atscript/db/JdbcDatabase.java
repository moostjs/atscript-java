package dev.atscript.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.sql.DataSource;

/** A database through JDBC. */
public final class JdbcDatabase implements Database {
  private final DataSource source;
  private final Transactions transactions;
  private final FieldCipher cipher;

  /** Known from the first connection on. */
  private volatile Dialect dialect;

  /** The transaction this thread is in, when they are this object's own. */
  private final ThreadLocal<Open> open = new ThreadLocal<>();

  /** How many writes this thread has done, to tell whether there was any in a piece of work. */
  private final ThreadLocal<long[]> writes = ThreadLocal.withInitial(() -> new long[1]);

  private static final class Open {
    final Connection connection;

    /** What the database took it back with. */
    RuntimeException over;

    Open(Connection connection) {
      this.connection = connection;
    }
  }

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
        columns,
        result -> {
          Dialect.Reader[] readers = new Dialect.Reader[columns.size()];
          for (int i = 0; i < readers.length; i++) {
            readers[i] = dialect.reader(result.getMetaData(), i + 1, columns.get(i));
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
        List.of(),
        result -> {
          result.next();
          return result.getLong(1);
        });
  }

  @Override
  public long update(Sql sql) {
    return prepared(sql, statement -> dialect.write(statement));
  }

  @Override
  public List<Object> insert(Sql sql) {
    return prepared(
        sql,
        true,
        statement -> {
          long rows = statement.executeLargeUpdate();
          List<Object> out = new ArrayList<>();
          try (ResultSet made = statement.getGeneratedKeys()) {
            while (made.next()) {
              out.add(made.getLong(1));
            }
          }
          // (the driver of MariaDB only tells the first)
          if (out.size() == 1 && rows > 1) {
            long step = step(statement.getConnection());
            for (int i = 1; i < rows; i++) {
              out.add((Long) out.get(0) + i * step);
            }
          }
          return out;
        });
  }

  /** How far apart the numbers made for the rows of one statement are. */
  private static long step(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("SELECT @@auto_increment_increment")) {
      result.next();
      return result.getLong(1);
    }
  }

  @Override
  public String columnType(AtTable table, AtColumn column) {
    String from = (table.schema() == null ? "" : Sql.quote(table.schema()) + ".");
    Sql none =
        new Sql(
            "SELECT " + Sql.quote(column.name()) + " FROM " + from + Sql.quote(table.name())
                + " WHERE 1=0",
            List.of());
    return run(none, List.of(), result -> result.getMetaData().getColumnTypeName(1));
  }

  @Override
  public <T> T transaction(Supplier<T> work) {
    if (inTransaction()) {
      return joined(work);
    }
    if (transactions != null) {
      return transactions.run(work);
    }
    try (Connection connection = source.getConnection()) {
      ready(connection);
      boolean auto = connection.getAutoCommit();
      dialect.begin(connection);
      Open own = new Open(connection);
      open.set(own);
      try {
        T out = work.get();
        if (own.over != null) {
          throw own.over;
        }
        dialect.committing(connection);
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

  /**
   * Work in the transaction of the caller, who may catch its error and go on. A part of the work that
   * is stored cannot be taken back alone: the transaction ends with the error then.
   */
  private <T> T joined(Supplier<T> work) {
    long before = writes.get()[0];
    try {
      return work.get();
    } catch (RuntimeException e) {
      if (writes.get()[0] != before && over() == null) {
        over(e);
      }
      throw e;
    }
  }

  private RuntimeException over() {
    Open own = open.get();
    return own != null ? own.over : transactions != null ? transactions.over() : null;
  }

  private void over(RuntimeException error) {
    if (transactions == null) {
      open.get().over = error;
    } else {
      transactions.over(error);
    }
  }

  @Override
  public boolean inTransaction() {
    return transactions == null ? open.get() != null : transactions.active();
  }

  private RuntimeException refused(Sql sql, SQLException e) {
    // (null: there was no connection)
    if (dialect == null) {
      return new DatabaseException(sql, e);
    }
    RuntimeException refused = dialect.refused(sql, e);
    String rule =
        refused instanceof ConstraintViolation || sql.text().startsWith("SELECT")
            ? null
            : dialect.rule(e);
    return rule == null ? refused : RequestException.rule(rule, e);
  }

  private void committing() {
    try (Connection connection = source.getConnection()) {
      dialect.committing(connection);
    } catch (SQLException e) {
      throw refused(new Sql("COMMIT", List.of()), e);
    }
  }

  private void ready(Connection connection) throws SQLException {
    if (dialect == null) {
      Dialect found = Dialect.ofProduct(connection.getMetaData().getDatabaseProductName());
      found.first(connection);
      dialect = found;
    }
    dialect.ready(connection, transactions == null);
  }

  interface Work<R> {
    R from(ResultSet result) throws SQLException;
  }

  private interface Run<R> {
    R with(PreparedStatement statement) throws SQLException;
  }

  private <R> R run(Sql sql, List<AtColumn> columns, Work<R> work) {
    return prepared(sql, statement -> dialect.read(sql, statement, columns, work));
  }

  private <R> R prepared(Sql sql, Run<R> run) {
    return prepared(sql, false, run);
  }

  private <R> R prepared(Sql sql, boolean keys, Run<R> run) {
    Open own = open.get();
    RuntimeException over = over();
    if (over != null) {
      throw over;
    }
    try {
      if (own != null) {
        return prepared(own.connection, sql, keys, run);
      }
      try (Connection connection = source.getConnection()) {
        ready(connection);
        return prepared(connection, sql, keys, run);
      }
    } catch (SQLException e) {
      throw refused(sql, e);
    }
  }

  private <R> R prepared(Connection connection, Sql sql, boolean keys, Run<R> run)
      throws SQLException {
    String text = dialect.text(sql.text());
    try (PreparedStatement statement =
        keys
            ? connection.prepareStatement(text, Statement.RETURN_GENERATED_KEYS)
            : connection.prepareStatement(text)) {
      int at = 1;
      for (Object param : sql.params()) {
        dialect.bind(statement, at++, param);
      }
      R out = run.with(statement);
      if (!text.startsWith("SELECT")) {
        writes.get()[0]++;
      }
      return out;
    } catch (SQLException e) {
      if (inTransaction() && dialect.over(connection, e)) {
        RuntimeException over = refused(sql, e);
        over(over);
        throw over;
      }
      if (transactions != null && transactions.active()) {
        transactions.beforeCommit(this::committing);
      }
      throw e;
    }
  }
}
