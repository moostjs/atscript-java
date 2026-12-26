package dev.atscript.db;

import dev.atscript.db.GeoSearch.Point;
import dev.atscript.db.TotalsLevel.Bucket;
import java.sql.PreparedStatement;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** MongoDB, as far as the rest has to know: it has no statements, {@link MongoRows} asks it. */
final class MongoDialect extends Dialect {
  static final MongoDialect INSTANCE = new MongoDialect();

  private MongoDialect() {}

  private static UnsupportedOperationException none() {
    return new UnsupportedOperationException("MongoDB takes no SQL");
  }

  /** (a dot leads into an object) */
  @Override
  String alias(String name) {
    return name.replace('.', '\uFF0E');
  }

  @Override
  boolean documents() {
    return true;
  }

  @Override
  int integerBits(String sqlType) {
    return 0;
  }

  @Override
  boolean nullsLargest() {
    return false;
  }

  @Override
  boolean vectors(Database database) {
    return true;
  }

  @Override
  SearchIndex searchIndex(Map<String, Object> raw, AtTable table) {
    return raw.containsKey("atlas")
        ? new AtlasSearchIndex(raw, table)
        : new MongoSearchIndex(raw, table);
  }

  // ── SQL ───────────────────────────────────────────────────────────────────

  @Override
  Sql oneOf(AtColumn column, List<Object> values) {
    throw none();
  }

  @Override
  Sql matches(AtColumn column, String text, String source, String flags) {
    throw none();
  }

  @Override
  String digits(String number) {
    throw none();
  }

  @Override
  String unlimited() {
    throw none();
  }

  @Override
  String floating(String expression) {
    throw none();
  }

  @Override
  String extreme(boolean least, boolean yesOrNo, String column) {
    throw none();
  }

  @Override
  String any(String column, AtColumn held) {
    throw none();
  }

  @Override
  String bucket(String column, Bucket bucket) {
    throw none();
  }

  @Override
  Sql distance(String column, Point point) {
    throw none();
  }

  @Override
  Sql within(String column, Point point, double meters) {
    throw none();
  }

  @Override
  Sql around(String column, Point point, double meters) {
    throw none();
  }

  @Override
  String rowId() {
    throw none();
  }

  @Override
  boolean insertsRows() {
    throw none();
  }

  @Override
  String locked() {
    throw none();
  }

  @Override
  boolean checksKeys() {
    return false;
  }

  @Override
  boolean namesKeys() {
    throw none();
  }

  @Override
  void bind(PreparedStatement statement, int at, Object param) {
    throw none();
  }

  @Override
  Reader reader(ResultSetMetaData result, int at, AtColumn column) {
    throw none();
  }

  @Override
  RuntimeException refused(Sql sql, SQLException e) {
    throw none();
  }
}
