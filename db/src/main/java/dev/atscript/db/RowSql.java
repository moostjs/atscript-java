package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** The write statements of a table. Columns go in the order of the model: few texts, planned once. */
final class RowSql {
  /** A column a row says nothing about. */
  private static final Object ABSENT = new Object();

  private static final int MAX_PARAMS = 60_000;

  private final AtTable table;
  private final Database database;
  private final List<AtColumn> stored;
  private final List<AtColumn> keys;
  private final String name;
  private final String returning;

  /** Whether each point column is of the type of PostGIS; asked once. */
  private final Map<AtColumn, Boolean> points = new ConcurrentHashMap<>();

  RowSql(AtTable table, Database database) {
    this.table = table;
    this.database = database;
    this.stored = table.columns().values().stream().filter(c -> !c.derived()).toList();
    this.keys = table.primaryKey().stream().map(table.columns()::get).toList();
    this.name =
        (table.schema() == null ? "" : Sql.quote(table.schema()) + ".") + Sql.quote(table.name());
    this.returning = keys.isEmpty() ? "" : " RETURNING " + names(keys);
  }

  List<AtColumn> keys() {
    return keys;
  }

  String returningKeys() {
    return returning;
  }

  /** The value a row gives a column, or null; the database computes derived ones. */
  Object given(Object[] cells, AtColumn column) {
    int at = stored.indexOf(column);
    return at < 0 || cells[at] == ABSENT ? null : cells[at];
  }

  /**
   * The id clients get for a stored row: the value of a key of one field, else an object; null when
   * the table has none. {@code made} are the keys as the database returned them.
   */
  Object id(Object[] cells, Object[] made) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < keys.size(); i++) {
      AtColumn key = keys.get(i);
      Object value = given(cells, key);
      if (value == null) {
        value = RowPlan.value(key, made[i], false);
      }
      if (value == null || keys.size() == 1) {
        return value;
      }
      out.put(key.path(), value);
    }
    return out.isEmpty() ? null : out;
  }

  static String names(List<AtColumn> columns) {
    return String.join(", ", columns.stream().map(c -> Sql.quote(c.name())).toList());
  }

  // ── Values ────────────────────────────────────────────────────────────────

  /** What each stored column of a whole row gets. */
  Object[] cells(Map<String, Object> row) {
    Object[] out = new Object[stored.size()];
    for (int i = 0; i < out.length; i++) {
      AtColumn column = stored.get(i);
      Object value = cell(column, row);
      if (value != ABSENT && value != null && column.key()) {
        checkKey(column, value);
      }
      out[i] = value == ABSENT ? ABSENT : param(column, value);
    }
    return out;
  }

  /** A field of an object that is not there is null; one its object leaves out is up to the column. */
  private static Object cell(AtColumn column, Map<String, Object> row) {
    String path = column.path();
    if (column.storage() == AtColumn.Storage.COLUMN || path.indexOf('.') < 0) {
      return row.containsKey(path) ? row.get(path) : ABSENT;
    }
    if (!(Values.at(row, path.substring(0, path.lastIndexOf('.'))) instanceof Map<?, ?> around)) {
      return column.key() ? ABSENT : null;
    }
    String last = path.substring(path.lastIndexOf('.') + 1);
    return around.containsKey(last) ? around.get(last) : column.partial() ? null : ABSENT;
  }

  static void checkKey(AtColumn column, Object value) {
    String refusal = RowKeys.refusal(column, value);
    if (refusal != null) {
      throw RequestException.invalidQuery("", refusal);
    }
  }

  /** The value as the column takes it. */
  private Object param(AtColumn column, Object value) {
    if (value == null) {
      return null;
    }
    if (column.encrypted()) {
      return database.cipher().seal(value);
    }
    if (column.point()
        && value instanceof List<?> point
        && point.size() == 2
        && nativePoint(column)) {
      return "SRID=4326;POINT(" + JsValues.string(point.get(0)) + " "
          + JsValues.string(point.get(1)) + ")";
    }
    if (column.storage() == AtColumn.Storage.JSON
        || value instanceof Map
        || value instanceof List) {
      return AtJson.write(value);
    }
    return switch (column.design()) {
      case "decimal" -> value instanceof Number n ? Numbers.decimalText(n) : value;
      case "long" -> {
        String exact = Numbers.longText(value);
        yield exact == null ? value : exact;
      }
      default -> value;
    };
  }

  private boolean nativePoint(AtColumn column) {
    return points.computeIfAbsent(
        column, c -> database.columnType(table, c).endsWith("geography"));
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** {@code INSERT INTO … VALUES …} for the rows, in as few statements as their size allows. */
  List<Insert> inserts(List<Object[]> rows) {
    List<Integer> used = new ArrayList<>();
    for (int i = 0; i < stored.size(); i++) {
      int column = i;
      if (rows.stream().anyMatch(row -> row[column] != ABSENT)) {
        used.add(i);
      }
    }
    int size = Math.max(1, MAX_PARAMS / Math.max(1, used.size()));
    List<Insert> out = new ArrayList<>();
    for (int from = 0; from < rows.size(); from += size) {
      int to = Math.min(rows.size(), from + size);
      out.add(insert(rows.subList(from, to), used, from));
    }
    return out;
  }

  /** {@code first} is the place of its first row among all. */
  record Insert(Sql sql, int first, int rows) {}

  private Insert insert(List<Object[]> rows, List<Integer> used, int first) {
    if (used.isEmpty()) {
      // (rows without a column: DEFAULT VALUES makes only one)
      String none = " SELECT FROM generate_series(1, " + rows.size() + ")";
      return new Insert(new Sql("INSERT INTO " + name + none, List.of()), first, rows.size());
    }
    StringBuilder text =
        new StringBuilder("INSERT INTO ")
            .append(name)
            .append(" (")
            .append(names(used.stream().map(stored::get).toList()))
            .append(") VALUES ");
    List<Object> params = new ArrayList<>(rows.size() * used.size());
    for (int r = 0; r < rows.size(); r++) {
      text.append(r > 0 ? ", (" : "(");
      for (int i = 0; i < used.size(); i++) {
        Object value = rows.get(r)[used.get(i)];
        text.append(i > 0 ? ", " : "").append(value == ABSENT ? "DEFAULT" : "?");
        if (value != ABSENT) {
          params.add(value);
        }
      }
      text.append(")");
    }
    return new Insert(new Sql(text.toString(), params), first, rows.size());
  }

  /** What an UPDATE sets, and where. */
  final class Update {
    private final StringBuilder set = new StringBuilder();
    private final List<Object> params = new ArrayList<>();

    private StringBuilder next(AtColumn column) {
      return set.append(set.isEmpty() ? "" : ", ").append(Sql.quote(column.name())).append(" = ");
    }

    Update value(AtColumn column, Object value) {
      next(column).append('?');
      params.add(param(column, value));
      return this;
    }

    Update operation(AtColumn column, Values.FieldOp op) {
      next(column)
          .append("COALESCE(").append(Sql.quote(column.name())).append(", 0) ")
          .append(op.multiply() ? '*' : '+').append(" ?");
      params.add(op.operand());
      return this;
    }

    Update bump(AtColumn version) {
      next(version).append(Sql.quote(version.name())).append(" + 1");
      return this;
    }

    /** The one row of a filter, when its version is still {@code expected}. */
    Sql where(Map<String, Object> filter, AtColumn version, Object expected, boolean returnKeys) {
      Sql where = one(filter);
      List<Object> all = new ArrayList<>(params);
      all.addAll(where.params());
      String text = "UPDATE " + name + " SET " + set + " WHERE " + where.text();
      if (expected != null) {
        text += " AND " + Sql.quote(version.name()) + " = ?";
        all.add(expected);
      }
      return new Sql(returnKeys ? text + returning : text, all);
    }
  }

  /** Every column anew: what the row leaves out is back at its default, or null. */
  Update replace(Object[] cells) {
    Update out = new Update();
    WriteLayout layout = table.writes();
    List<AtColumn> count = new ArrayList<>();
    for (int i = 0; i < cells.length; i++) {
      AtColumn column = stored.get(i);
      if (column.path().equals(table.versionColumn())
          || layout.insertOnly.contains(topName(column))
          || cells[i] == ABSENT && column.key()) {
        continue;
      }
      if (layout.count.contains(column.path())) {
        count.add(column);
      } else if (cells[i] == ABSENT && column.nativeDefault()) {
        out.next(column).append("DEFAULT");
      } else {
        out.next(column).append('?');
        out.params.add(cells[i] == ABSENT ? null : cells[i]);
      }
    }
    count.forEach(column -> out.operation(column, new Values.FieldOp(false, 1)));
    return out;
  }

  /** The changes of a patch; {@code arrays} are the lists its operators came to. */
  Update patch(RowPatch patch, Map<String, List<Object>> arrays) {
    Update out = new Update();
    for (AtColumn column : stored) {
      String path = column.path();
      if (arrays.containsKey(path)) {
        out.value(column, arrays.get(path));
      } else if (patch.values.containsKey(path)) {
        out.value(column, patch.values.get(path));
      } else if (patch.ops.containsKey(path)) {
        out.operation(column, patch.ops.get(path));
      }
    }
    return out;
  }

  private static String topName(AtColumn column) {
    int dot = column.path().indexOf('.');
    return dot < 0 ? column.path() : column.path().substring(0, dot);
  }

  Sql delete(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter);
    if (exactKey(filter)) {
      return new Sql("DELETE FROM " + name + " WHERE " + where.text(), where.params());
    }
    // (the filter twice: a row changed out of it meanwhile stays)
    List<Object> params = new ArrayList<>(where.params());
    params.addAll(where.params());
    return new Sql(
        "DELETE FROM " + name + " WHERE " + where.text() + " AND " + limitOne(where), params);
  }

  Sql deleteAll(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter);
    return new Sql("DELETE FROM " + name + " WHERE " + where.text(), where.params());
  }

  Sql count(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter);
    return new Sql("SELECT COUNT(*) as cnt FROM " + name + " WHERE " + where.text(), where.params());
  }

  Sql select(List<AtColumn> columns, Map<String, Object> filter, String after) {
    Sql where = FilterSql.where(table, filter);
    return new Sql(
        "SELECT " + names(columns) + " FROM " + name + " WHERE " + where.text() + after,
        where.params());
  }

  /** The condition for one row at most. */
  private Sql one(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter);
    return exactKey(filter) ? where : new Sql(limitOne(where), where.params());
  }

  /** By key, not by place: a row changed by another transaction meanwhile is still found. */
  private String limitOne(Sql where) {
    String key = keys.isEmpty() ? "ctid" : names(keys);
    return (keys.size() > 1 ? "(" + key + ") IN" : key + " =")
        + " (SELECT " + key + " FROM " + name + " WHERE " + where.text() + " LIMIT 1)";
  }

  private boolean exactKey(Map<String, Object> filter) {
    List<String> key = table.primaryKey();
    return !key.isEmpty()
        && filter.size() == key.size()
        && key.stream()
            .allMatch(
                field ->
                    filter.get(field) instanceof String
                        || filter.get(field) instanceof Number
                        || filter.get(field) instanceof Boolean);
  }
}
