package dev.atscript.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;
import java.time.zone.ZoneRules;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.WeakHashMap;
import org.sqlite.Function;
import org.sqlite.SQLiteConfig.TransactionMode;
import org.sqlite.SQLiteConnection;

/** What a connection to SQLite needs before its first statement. */
final class SqliteConnections {
  /**
   * The start of the bucket a time is in, as text. Its other argument names the unit, the zone and
   * the first day of a week, with a space between them: every argument takes its time for each row.
   */
  static final String BUCKET = "atscript_bucket";

  /** The numbers of the types of a value. */
  private static final int INTEGER = 1;
  private static final int FLOATING = 2;

  /** Times a calendar is reckoned with; others are in no bucket. */
  private static final double FROM_TIME = 86_400_000;
  private static final double TO_TIME = 32_503_680_000_000.0;

  private static final Map<Connection, Boolean> READY =
      Collections.synchronizedMap(new WeakHashMap<>());

  private SqliteConnections() {}

  static void ready(Connection connection, boolean own) throws SQLException {
    SQLiteConnection physical = connection.unwrap(SQLiteConnection.class);
    if (READY.containsKey(physical)) {
      return;
    }
    if (own) {
      try (Statement statement = physical.createStatement()) {
        statement.execute("PRAGMA foreign_keys = ON");
      }
    } else if (!keepsKeys(physical)) {
      // (inside of a transaction, which this connection may be in, it cannot be turned on)
      throw new IllegalStateException(
          "The connections to SQLite do not check foreign keys: its address has to say so, as in"
              + " jdbc:sqlite:app.db?foreign_keys=true&transaction_mode=IMMEDIATE");
    }
    Function.create(physical, BUCKET, new Buckets(), 2, Function.FLAG_DETERMINISTIC);
    READY.put(physical, true);
  }

  private static boolean keepsKeys(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet result = statement.executeQuery("PRAGMA foreign_keys")) {
      return result.next() && result.getInt(1) == 1;
    }
  }

  /**
   * Begins a transaction that may write from the start: one that only finds out later has to fail
   * when another one was faster, instead of waiting for it.
   */
  static void begin(Connection connection) throws SQLException {
    connection
        .unwrap(SQLiteConnection.class)
        .getConnectionConfig()
        .setTransactionMode(TransactionMode.IMMEDIATE);
    connection.setAutoCommit(false);
  }

  /** The function. A statement asks it for the same kind of bucket for all of its rows. */
  private static final class Buckets extends Function {
    private static final int HOUR = 3600;
    private static final int DAY = 24 * HOUR;
    private static final int KEPT = 10_000;

    private String kind;
    private ZoneRules rules;
    private String unit;
    private DayOfWeek first;

    /** The buckets of days, or of hours, by their number since 1970: times are often near each other. */
    private final Map<Long, String> known = new HashMap<>();

    @Override
    protected void xFunc() throws SQLException {
      int type = value_type(0);
      double time = type == INTEGER || type == FLOATING ? value_double(0) : Double.NaN;
      if (!(time >= FROM_TIME && time < TO_TIME)) {
        result();
        return;
      }
      know(value_text(1));
      Instant instant = Instant.ofEpochMilli((long) time);
      long local = instant.getEpochSecond() + rules.getOffset(instant).getTotalSeconds();
      long at = Math.floorDiv(local, unit.equals("hour") ? HOUR : DAY);
      String bucket = known.get(at);
      if (bucket == null) {
        if (known.size() == KEPT) {
          known.clear();
        }
        bucket = bucket(at);
        known.put(at, bucket);
      }
      result(bucket);
    }

    private void know(String kind) {
      if (kind.equals(this.kind)) {
        return;
      }
      String[] parts = kind.split(" ");
      known.clear();
      unit = parts[0];
      rules = ZoneId.of(parts[1]).getRules();
      first = DayOfWeek.of(Integer.parseInt(parts[2]));
      this.kind = kind;
    }

    private String bucket(long at) {
      if (unit.equals("hour")) {
        long hour = Math.floorMod(at, 24L);
        return LocalDate.ofEpochDay(Math.floorDiv(at, 24L)) + (hour < 10 ? "T0" : "T") + hour + ":00";
      }
      LocalDate day = LocalDate.ofEpochDay(at);
      LocalDate start =
          switch (unit) {
            case "day" -> day;
            case "week" -> day.with(TemporalAdjusters.previousOrSame(first));
            case "month" -> day.withDayOfMonth(1);
            case "quarter" -> LocalDate.of(day.getYear(), (day.getMonthValue() - 1) / 3 * 3 + 1, 1);
            case "year" -> day.withDayOfYear(1);
            default -> throw new IllegalArgumentException("Unknown unit: " + unit);
          };
      return start.toString();
    }
  }
}
