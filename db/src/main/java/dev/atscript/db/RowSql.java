package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.internal.JsValues;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/** The write statements of a table. Columns go in the order of the model: few texts, planned once. */
final class RowSql {
  /** A column a row says nothing about. */
  private static final Object ABSENT = new Object();

  /** The place of a row among those of a statement. */
  private static final String PLACE = Sql.quote("__as_place");

  private final AtTable table;
  private final Database database;
  private final List<AtColumn> stored;
  private final List<AtColumn> keys;
  private final String name;

  /** Which of the keys the database makes, when it only tells the numbers it made; else -1. */
  private final int numbered;

  /** The column that takes a number of a client only when it is told so; null for none. */
  private final AtColumn guarded;

  /** The type each point column really has; asked once. */
  private final Map<AtColumn, String> places = new ConcurrentHashMap<>();

  /** Whose the related rows are that filters name. */
  private final Supplier<RowOwner> owner;

  RowSql(AtTable table, Database database, Supplier<RowOwner> owner) {
    this.owner = owner;
    this.table = table;
    this.database = database;
    this.stored = table.columns().values().stream().filter(c -> !c.derived()).toList();
    this.keys = table.primaryKey().stream().map(table.columns()::get).toList();
    this.name =
        (table.schema() == null ? "" : Sql.quote(table.schema()) + ".") + Sql.quote(table.name());
    this.numbered =
        table.dialect().returnsRows()
            ? -1
            : IntStream.range(0, keys.size())
                .filter(i -> "increment".equals(keys.get(i).defaultKind()))
                .findFirst()
                .orElse(-1);
    this.guarded =
        table.dialect().guardsNumbers()
            ? stored.stream()
                .filter(column -> "increment".equals(column.defaultKind()))
                .findFirst()
                .orElse(null)
            : null;
  }

  /** Whether a write tells the keys of its rows. */
  private boolean returning() {
    return !keys.isEmpty() && table.dialect().returnsRows();
  }

  List<AtColumn> keys() {
    return keys;
  }

  /** Whether the database makes the key of the row, or a part of it. */
  private boolean lacksKey(Object[] cells) {
    return keys.stream().anyMatch(key -> given(cells, key) == null);
  }

  /** Whether the database makes the number that is, or is in, the key of the row. */
  private boolean numbered(Object[] cells) {
    return numbered >= 0 && (given(cells, keys.get(numbered)) == null || zero(cells));
  }

  /** (the database makes a number for a zero as well, unless it is told not to) */
  private boolean zero(Object[] cells) {
    return String.valueOf(given(cells, keys.get(numbered))).matches("-?0+(\\.0*)?");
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
      Object value = i == numbered && made[i] != null ? null : given(cells, key);
      // (as clients have it, whatever the database was given)
      value = RowPlan.value(key, value == null ? made[i] : value);
      if (value == null || keys.size() == 1) {
        return value;
      }
      out.put(key.path(), value);
    }
    return out.isEmpty() ? null : out;
  }

  static String names(List<AtColumn> columns) {
    StringBuilder out = new StringBuilder();
    for (AtColumn column : columns) {
      out.append(out.isEmpty() ? "" : ", ").append(Sql.quote(column.name()));
    }
    return out.toString();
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
    return value == null ? null : table.dialect().param(column, plain(column, value));
  }

  private Object plain(AtColumn column, Object value) {
    if (column.encrypted()) {
      return database.cipher().seal(value);
    }
    if (column.point() && value instanceof List<?> point && point.size() == 2) {
      Object place = place(column, point);
      if (place != null) {
        return place;
      }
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

  private Object place(AtColumn column, List<?> point) {
    if (!table.dialect().places()) {
      return null;
    }
    return table
        .dialect()
        .place(
            places.computeIfAbsent(column, c -> database.columnType(table, c)),
            Numbers.ofJs(point.get(0)),
            Numbers.ofJs(point.get(1)));
  }

  // ── Statements ────────────────────────────────────────────────────────────

  /** {@code INSERT INTO … VALUES …} for the rows, in as few statements as their size allows. */
  List<Insert> inserts(List<Object[]> rows) {
    if (!table.dialect().insertsRows()) {
      List<Insert> each = new ArrayList<>(rows.size());
      for (int i = 0; i < rows.size(); i++) {
        each.add(insert(rows.get(i), i));
      }
      return each;
    }
    List<Integer> used = new ArrayList<>();
    for (int i = 0; i < stored.size(); i++) {
      int column = i;
      if (rows.stream().anyMatch(row -> row[column] != ABSENT)) {
        used.add(i);
      }
    }
    boolean empty = used.stream().allMatch(i -> stored.get(i) == guarded);
    int size =
        Math.min(
            table.dialect().maxRows(empty),
            Math.max(1, table.dialect().maxParams() / Math.max(1, used.size())));
    List<Insert> out = new ArrayList<>();
    int from = 0;
    for (int to = 1; to <= rows.size(); to++) {
      // (the numbers made for the rows of a statement are only told when it is all of its rows)
      if (to == rows.size()
          || to - from == size
          || numbered >= 0 && numbered(rows.get(to)) != numbered(rows.get(from))
          || guarded(rows.get(to)) != guarded(rows.get(from))
          || inOrder(rows.get(from)) && !sameColumns(rows.get(to), rows.get(from))) {
        out.add(insert(rows.subList(from, to), used, from));
        from = to;
      }
    }
    return out;
  }

  /** Whether the row brings the number the database would make. */
  private boolean guarded(Object[] cells) {
    return guarded != null && given(cells, guarded) != null;
  }

  /**
   * Whether the numbers made for rows like this one are to be told apart: they are made in the order
   * of the rows, but the database may tell them in another one.
   */
  private boolean inOrder(Object[] cells) {
    return guarded != null && keys.contains(guarded) && !guarded(cells);
  }

  /** Whether two rows have a value for the same columns, and for any at all. */
  private boolean sameColumns(Object[] one, Object[] other) {
    boolean any = false;
    for (int i = 0; i < one.length; i++) {
      if ((one[i] == ABSENT) != (other[i] == ABSENT) && stored.get(i) != guarded) {
        return false;
      }
      any |= one[i] != ABSENT && stored.get(i) != guarded;
    }
    return any;
  }

  /** The text of an insert, which may tell the keys of its rows. */
  Sql statement(Insert insert, boolean returning) {
    Sql sql =
        returning ? table.dialect().returning(insert.sql(), insert.at(), keys) : insert.sql();
    return insert.numbers()
        ? new Sql(table.dialect().numbering(name, sql.text()), sql.params())
        : sql;
  }

  /** Runs an insert of the rows and gives what the database made of their keys. */
  List<Object[]> insert(Insert insert, List<Object[]> rows) {
    // (SQL Server needs three statements to tell keys: it is only asked for those the rows lack)
    if (returning()
        && (!table.dialect().guardsNumbers() || rows.stream().anyMatch(this::lacksKey))) {
      List<Object[]> made = database.select(statement(insert, true), keys);
      if (made.size() > 1 && inOrder(rows.get(0))) {
        int number = keys.indexOf(guarded);
        made.sort(Comparator.comparing(key -> new BigDecimal(String.valueOf(key[number]))));
      }
      return made;
    }
    List<Object[]> out = new ArrayList<>(rows.size());
    if (numbered < 0 || !numbered(rows.get(0))) {
      database.update(statement(insert, false));
      rows.forEach(row -> out.add(new Object[keys.size()]));
      return out;
    }
    List<Object> made = database.insert(insert.sql());
    for (int i = 0; i < rows.size(); i++) {
      Object[] key = new Object[keys.size()];
      key[numbered] = i < made.size() ? made.get(i) : null;
      out.add(key);
    }
    return out;
  }

  /**
   * @param at where the names of the columns end in its text
   * @param first the place of its first row among all
   * @param numbers whether the rows bring numbers the database would make
   */
  record Insert(Sql sql, int at, int first, int rows, boolean numbers) {}

  private Insert insert(List<Object[]> rows, List<Integer> all, int first) {
    boolean numbers = guarded(rows.get(0));
    List<Integer> used =
        guarded == null || numbers
            ? all
            : all.stream().filter(i -> stored.get(i) != guarded).toList();
    StringBuilder text = new StringBuilder("INSERT INTO ").append(name);
    if (used.isEmpty()) {
      // (rows without a column: DEFAULT VALUES makes only one)
      Sql none = new Sql(text + table.dialect().noColumns(rows.size()), List.of());
      return new Insert(none, text.length(), first, rows.size(), false);
    }
    text.append(" (").append(names(used.stream().map(stored::get).toList())).append(")");
    int at = text.length();
    if (rows.size() > 1 && inOrder(rows.get(0))) {
      return inOrder(rows, first);
    }
    text.append(" VALUES ");
    List<Object> params = new ArrayList<>(rows.size() * used.size());
    for (int r = 0; r < rows.size(); r++) {
      text.append(r > 0 ? ", (" : "(");
      for (int i = 0; i < used.size(); i++) {
        Object value = rows.get(r)[used.get(i)];
        text.append(i > 0 ? ", " : "")
            .append(
                value == ABSENT
                    ? "DEFAULT"
                    : rows.size() > 1 ? table.dialect().listed(stored.get(used.get(i))) : "?");
        if (value != ABSENT) {
          params.add(value);
        }
      }
      text.append(")");
    }
    return new Insert(new Sql(text.toString(), params), at, first, rows.size(), numbers);
  }

  /** The rows as a query with an order, in which the database makes their numbers. */
  private Insert inOrder(List<Object[]> rows, int first) {
    List<Integer> used =
        IntStream.range(0, stored.size())
            .filter(i -> rows.get(0)[i] != ABSENT && stored.get(i) != guarded)
            .boxed()
            .toList();
    String names = names(used.stream().map(stored::get).toList());
    StringBuilder text =
        new StringBuilder("INSERT INTO ").append(name).append(" (").append(names).append(")");
    int at = text.length();
    text.append(" SELECT ").append(names).append(" FROM (VALUES ");
    List<Object> params = new ArrayList<>(rows.size() * used.size());
    for (int r = 0; r < rows.size(); r++) {
      text.append(r > 0 ? ", (" : "(");
      for (int i : used) {
        text.append(table.dialect().listed(stored.get(i))).append(", ");
        params.add(rows.get(r)[i]);
      }
      text.append(r).append(")");
    }
    text.append(") AS \"__as_rows\" (").append(names).append(", ").append(PLACE)
        .append(") ORDER BY ").append(PLACE);
    return new Insert(new Sql(text.toString(), params), at, first, rows.size(), false);
  }

  /** One row; what it leaves out is up to the columns. */
  private Insert insert(Object[] row, int at) {
    List<AtColumn> given = new ArrayList<>();
    List<Object> params = new ArrayList<>();
    for (int i = 0; i < row.length; i++) {
      if (row[i] != ABSENT) {
        given.add(stored.get(i));
        params.add(row[i]);
      }
    }
    String text =
        given.isEmpty()
            ? "INSERT INTO " + name + table.dialect().noColumns(1)
            : "INSERT INTO " + name + " (" + names(given) + ") VALUES ("
                + String.join(", ", Collections.nCopies(params.size(), "?")) + ")";
    return new Insert(new Sql(text, params), 0, at, 1, false);
  }

  /** Runs a write of a row; {@code written} are its values by column, {@link #ABSENT} for none. */
  <T> T writing(Function<String, Object> written, Supplier<T> write) {
    try {
      return write.get();
    } catch (ConstraintViolation e) {
      if (e.kind() != ConstraintViolation.Kind.MISSING_TARGET || table.dialect().namesKeys()) {
        throw e;
      }
      boolean certain = true;
      for (WriteLayout.ForeignKey key : table.writes().foreignKeys) {
        List<Object> values = key.columns().stream().map(written).toList();
        if (!values.contains(ABSENT) && !values.contains(null)) {
          if (!leads(key, values)) {
            throw new ConstraintViolation(e.kind(), null, key.columns(), null, e);
          }
        } else if (values.contains(ABSENT)) {
          // (a key of several columns that was changed in part)
          certain &= values.stream().allMatch(value -> value == ABSENT || value == null);
        }
      }
      if (!certain) {
        throw e;
      }
      // (all of its own keys are right: it is one that others refer to)
      throw new ConstraintViolation(
          ConstraintViolation.Kind.STILL_REFERENCED, null, List.of(), null, e);
    }
  }

  private boolean leads(WriteLayout.ForeignKey key, List<Object> values) {
    String where =
        String.join(" AND ", key.to().stream().map(to -> Sql.quote(to) + " = ?").toList());
    String target =
        key.type() == null ? Sql.quote(key.target()) : table.linked(key.type()).quoted();
    return database.count(
            new Sql("SELECT COUNT(*) FROM " + target + " WHERE " + where, values))
        > 0;
  }

  /** The values of a row to insert, by column. */
  Function<String, Object> written(Object[] row) {
    return column -> {
      for (int i = 0; i < row.length; i++) {
        if (stored.get(i).name().equals(column)) {
          return row[i];
        }
      }
      return ABSENT;
    };
  }

  /** What an UPDATE sets, and where. */
  final class Update implements RowStore.Change {
    private final StringBuilder set = new StringBuilder();
    private final List<Object> params = new ArrayList<>();
    private final Map<String, Object> written = new HashMap<>();

    /** The values set, by column. */
    Function<String, Object> written() {
      return column -> written.getOrDefault(column, ABSENT);
    }

    private void set(AtColumn column, Object param) {
      next(column).append('?');
      params.add(param);
      written.put(column.name(), param);
    }

    private StringBuilder next(AtColumn column) {
      return set.append(set.isEmpty() ? "" : ", ").append(Sql.quote(column.name())).append(" = ");
    }

    Update value(AtColumn column, Object value) {
      set(column, param(column, value));
      return this;
    }

    Update operation(AtColumn column, Values.FieldOp op) {
      next(column)
          .append("COALESCE(").append(Sql.quote(column.name())).append(", 0) ")
          .append(op.multiply() ? '*' : '+').append(" ?");
      params.add(table.dialect().operand(column, op.operand()));
      return this;
    }

    @Override
    public void bump(AtColumn version) {
      next(version).append(Sql.quote(version.name())).append(" + 1");
    }

    Sql whereAll(Map<String, Object> filter) {
      Sql where = changed(filter);
      List<Object> all = new ArrayList<>(params);
      all.addAll(where.params());
      return new Sql("UPDATE " + name + " SET " + set + " WHERE " + where.text(), all);
    }

    /** The one row of a filter, when its version is still {@code expected}. */
    Sql where(Map<String, Object> filter, AtColumn version, Object expected, boolean returnKeys) {
      Sql where = one(filter);
      List<Object> all = new ArrayList<>(params);
      all.addAll(where.params());
      String verb = exactKey(filter) ? "UPDATE" : table.dialect().one("UPDATE");
      String text = verb + " " + name + " SET " + set;
      int at = text.length();
      text += " WHERE " + where.text();
      if (expected != null) {
        text += " AND " + Sql.quote(version.name()) + " = ?";
        all.add(expected);
      }
      Sql out = new Sql(text + table.dialect().lastOne(), all);
      return returnKeys && returning() ? table.dialect().returning(out, at, keys) : out;
    }
  }

  /**
   * Every column anew: what the row leaves out is back at its default, or null.
   *
   * @param left the fields that stay as they are, or objects
   */
  Update replace(Object[] cells, Set<String> left) {
    Update out = new Update();
    WriteLayout layout = table.writes();
    List<AtColumn> count = new ArrayList<>();
    for (int i = 0; i < cells.length; i++) {
      AtColumn column = stored.get(i);
      if (column.path().equals(table.versionColumn())
          || layout.insertOnly.contains(topName(column))
          || !left.isEmpty() && left(left, column.path())
          || column.key() && (cells[i] == ABSENT || column == guarded)) {
        continue;
      }
      if (layout.count.contains(column.path())) {
        count.add(column);
      } else if (cells[i] == ABSENT && column.nativeDefault()) {
        out.next(column).append("DEFAULT");
      } else {
        out.set(column, cells[i] == ABSENT ? null : cells[i]);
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

  private static boolean left(Set<String> left, String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (left.contains(path.substring(0, dot))) {
        return true;
      }
    }
    return left.contains(path);
  }

  private static String topName(AtColumn column) {
    int dot = column.path().indexOf('.');
    return dot < 0 ? column.path() : column.path().substring(0, dot);
  }

  Sql delete(Map<String, Object> filter) {
    if (exactKey(filter) || table.dialect().limitsWrites()) {
      Sql where = changed(filter);
      return new Sql(
          (exactKey(filter) ? "DELETE" : table.dialect().one("DELETE")) + " FROM " + name + " WHERE " + where.text()
              + table.dialect().lastOne(),
          where.params());
    }
    Sql one = one(filter);
    return new Sql("DELETE FROM " + name + " WHERE " + one.text(), one.params());
  }

  Sql deleteAll(Map<String, Object> filter) {
    Sql where = changed(filter);
    return new Sql("DELETE FROM " + name + " WHERE " + where.text(), where.params());
  }

  Sql count(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter, owner);
    return new Sql("SELECT COUNT(*) as cnt FROM " + name + " WHERE " + where.text(), where.params());
  }

  /** {@code locked}: the rows are to stay as they are until the transaction ends. */
  Sql select(
      List<AtColumn> columns, Map<String, Object> filter, String orderBy, Long limit,
      boolean locked) {
    Sql where = FilterSql.where(table, filter, owner);
    StringBuilder text =
        new StringBuilder("SELECT ").append(names(columns)).append(" FROM ").append(name)
            .append(locked ? table.dialect().lockedTable() : "")
            .append(" WHERE ").append(where.text()).append(orderBy);
    List<Object> params = new ArrayList<>(where.params());
    if (limit != null) {
      table.dialect().first(text, params, !orderBy.isEmpty(), limit);
    }
    return new Sql(text + (locked ? table.dialect().locked() : ""), params);
  }

  /** The stored rows with any of the values of a key. */
  Sql stored(List<AtColumn> key, List<List<Object>> values) {
    if (!table.dialect().comparesRows()) {
      String same =
          key.stream()
              .map(column -> Sql.quote(column.name()) + " = ?")
              .collect(Collectors.joining(" AND ", "(", ")"));
      return new Sql(
          "SELECT " + names(key) + " FROM " + name + " WHERE "
              + String.join(" OR ", Collections.nCopies(values.size(), same)),
          values.stream().flatMap(List::stream).toList());
    }
    String one = "(" + String.join(", ", Collections.nCopies(key.size(), "?")) + ")";
    return new Sql(
        "SELECT " + names(key) + " FROM " + name + " WHERE (" + names(key) + ") IN ("
            + String.join(", ", Collections.nCopies(values.size(), one)) + ")",
        values.stream().flatMap(List::stream).toList());
  }

  /** The condition for one row at most, where the statement itself does not say so. */
  private Sql one(Map<String, Object> filter) {
    Sql where = changed(filter);
    if (exactKey(filter) || table.dialect().limitsWrites() || scopedKey(filter)) {
      return where;
    }
    // (the filter twice: a row changed out of it meanwhile stays as it is)
    return both(where, new Sql(limitOne(where), where.params()));
  }

  /**
   * A condition beside an inner select: the select finds the row as it was before the statement waited
   * for another transaction, and only what stands beside it is asked again of the row as it is then.
   */
  private static Sql both(Sql beside, Sql select) {
    List<Object> params = new ArrayList<>(beside.params());
    params.addAll(select.params());
    return new Sql(beside.text() + " AND " + select.text(), params);
  }

  /** Whether a filter is the primary key with more conditions, as the rows a client may write. */
  private boolean scopedKey(Map<String, Object> filter) {
    return filter.size() == 1
        && filter.get("$and") instanceof List<?> all
        && all.stream().anyMatch(one -> one instanceof Map<?, ?> && exactKey(Values.object(one)));
  }

  /**
   * The condition of a write. Where a write may not read its own table, as one about related rows of
   * the same table does, the keys are collected first.
   */
  private Sql changed(Map<String, Object> filter) {
    Sql where = FilterSql.where(table, filter, owner);
    if (table.dialect().readsWritten() || !readsItself(where)) {
      return where;
    }
    if (keys.isEmpty()) {
      throw RequestException.badRequest(
          "",
          "MySQL cannot update or delete by a relational predicate that reads the table itself when"
              + " the table has no primary key",
          "REL_FILTER_NOT_SUPPORTED",
          null);
    }
    String key = names(keys);
    Sql collected =
        new Sql(
            (keys.size() > 1 ? "(" + key + ")" : key) + " IN (SELECT * FROM (SELECT DISTINCT " + key
                + " FROM " + name + " WHERE " + where.text() + ") AS \"_rfm\")",
            where.params());
    List<Map<String, Object>> beside = new ArrayList<>();
    for (Map<String, Object> part : RowStore.parts(filter)) {
      if (!readsItself(FilterSql.where(table, part, owner))) {
        beside.add(part);
      }
    }
    return beside.isEmpty()
        ? collected
        : both(FilterSql.where(table, Map.of("$and", beside), owner), collected);
  }

  private boolean readsItself(Sql where) {
    return where.text().contains(" FROM " + name + " ")
        || where.text().contains(" JOIN " + name + " ");
  }

  /** By key, not by place: a row changed by another transaction meanwhile is still found. */
  private String limitOne(Sql where) {
    String key = keys.isEmpty() ? table.dialect().rowId() : names(keys);
    return (keys.size() > 1 ? "(" + key + ") IN" : key + " =")
        + " (SELECT " + key + " FROM " + name + " WHERE " + where.text() + " LIMIT 1)";
  }

  private boolean exactKey(Map<String, Object> filter) {
    List<String> key = table.primaryKey();
    // (the owner of the row only says what the one with this key must hold)
    long more =
        table.ownership() == null || table.ownership().fields() == null
            ? 0
            : table.ownership().fields().stream()
                .filter(field -> !key.contains(field.path()) && filter.containsKey(field.path()))
                .count();
    return !key.isEmpty()
        && filter.size() == key.size() + more
        && key.stream()
            .allMatch(
                field ->
                    filter.get(field) instanceof String
                        || filter.get(field) instanceof Number
                        || filter.get(field) instanceof Boolean);
  }
}
