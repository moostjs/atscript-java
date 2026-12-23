package dev.atscript.db;

import dev.atscript.AtJson;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Inserts the rows whose keys are free. The database tells the keys of the rows it stored, not which
 * rows those were: they are told apart by comparing keys, or, where that is unclear, by inserting
 * the rows one by one.
 */
final class InsertIgnoring {
  /** In place of the id of a row that was left out. */
  static final Object CONFLICT = new Object();

  private static final String IGNORE = " ON CONFLICT DO NOTHING";
  private static final Pattern FRACTION = Pattern.compile("-?\\d+\\.\\d+");

  private final Database database;
  private final RowSql sql;
  private final List<List<AtColumn>> keys = new ArrayList<>();
  private final List<AtColumn> returned;

  InsertIgnoring(AtTable table, Database database, RowSql sql) {
    this.database = database;
    this.sql = sql;
    if (!sql.keys().isEmpty()) {
      keys.add(sql.keys());
    }
    for (WriteLayout.Unique unique : table.writes().uniques) {
      keys.add(
          unique.columns().stream()
              .map(name -> column(table, name))
              .toList());
    }
    Set<AtColumn> all = new LinkedHashSet<>();
    keys.forEach(all::addAll);
    returned = List.copyOf(all);
  }

  private static AtColumn column(AtTable table, String name) {
    return table.columns().values().stream()
        .filter(column -> column.name().equals(name))
        .findFirst()
        .orElseThrow();
  }

  /** The ids of the rows, {@link #CONFLICT} for those left out. Needs a transaction for several. */
  List<Object> run(List<Object[]> rows) {
    List<Object> out = new ArrayList<>();
    List<Integer> sent = new ArrayList<>();
    List<Set<String>> seen = new ArrayList<>();
    keys.forEach(key -> seen.add(new HashSet<>()));
    for (int i = 0; i < rows.size(); i++) {
      out.add(CONFLICT);
      List<String> texts = new ArrayList<>();
      boolean taken = false;
      for (int k = 0; k < keys.size(); k++) {
        String text = given(rows.get(i), keys.get(k));
        texts.add(text);
        taken |= text != null && seen.get(k).contains(text);
      }
      if (taken) {
        continue;
      }
      for (int k = 0; k < keys.size(); k++) {
        if (texts.get(k) != null) {
          seen.get(k).add(texts.get(k));
        }
      }
      sent.add(i);
    }
    List<Object[]> cells = sent.stream().map(rows::get).toList();
    if (cells.isEmpty()) {
      return out;
    }
    for (RowSql.Insert insert : sql.inserts(cells)) {
      List<Object[]> batch = cells.subList(insert.first(), insert.first() + insert.rows());
      List<Object> ids =
          sql.writing(sql.written(batch.get(0)), () -> insert(insert.sql(), batch));
      for (int i = 0; i < ids.size(); i++) {
        out.set(sent.get(insert.first() + i), ids.get(i));
      }
    }
    return out;
  }

  private List<Object> insert(Sql insert, List<Object[]> rows) {
    if (keys.isEmpty()) {
      database.update(insert.then(IGNORE));
      return new ArrayList<>(Collections.nCopies(rows.size(), null));
    }
    Sql text = insert.then(IGNORE + " RETURNING " + RowSql.names(returned));
    if (rows.size() == 1) {
      List<Object[]> made = database.select(text, returned);
      // (a table without a primary key gives no id)
      return Collections.singletonList(
          made.isEmpty() ? CONFLICT : id(rows.get(0), made.get(0)));
    }
    database.update(new Sql("SAVEPOINT atscript_ignore", List.of()));
    List<Object> ids = match(rows, database.select(text, returned));
    if (ids != null) {
      database.update(new Sql("RELEASE SAVEPOINT atscript_ignore", List.of()));
      return ids;
    }
    database.update(new Sql("ROLLBACK TO SAVEPOINT atscript_ignore", List.of()));
    ids = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) {
      List<Object[]> row = rows.subList(i, i + 1);
      ids.addAll(insert(sql.inserts(row).get(0).sql(), row));
    }
    return ids;
  }

  private Object id(Object[] row, Object[] made) {
    Object[] key = new Object[sql.keys().size()];
    for (int i = 0; i < key.length; i++) {
      key[i] = made[returned.indexOf(sql.keys().get(i))];
    }
    return sql.id(row, key);
  }

  // ── Which rows were stored ────────────────────────────────────────────────

  /** The ids by comparing keys, or null when they do not tell for sure. */
  private List<Object> match(List<Object[]> rows, List<Object[]> made) {
    List<Object> out = new ArrayList<>();
    int next = 0;
    for (Object[] row : rows) {
      if (made.size() == rows.size() || made.isEmpty()) {
        out.add(made.isEmpty() ? CONFLICT : id(row, made.get(next++)));
        continue;
      }
      boolean known = false;
      boolean same = next < made.size();
      boolean similar = same;
      boolean plain = true;
      for (List<AtColumn> key : keys) {
        String text = given(row, key);
        if (text == null) {
          continue;
        }
        known = true;
        if (next < made.size()) {
          same &= text.equals(returned(made.get(next), key));
          similar &= similar(row, made.get(next), key);
        }
        plain &= key.stream().allMatch(column -> plain(column, sql.given(row, column)));
      }
      if (!known || !same && (similar || !plain)) {
        return null;
      }
      out.add(same ? id(row, made.get(next++)) : CONFLICT);
    }
    return next == made.size() || made.isEmpty() ? out : null;
  }

  /** One text for the values of a key, null when one is missing: such keys never conflict. */
  private String given(Object[] row, List<AtColumn> key) {
    return text(key, column -> sql.given(row, column));
  }

  private String returned(Object[] made, List<AtColumn> key) {
    return text(key, column -> made[returned.indexOf(column)]);
  }

  private static String text(
      List<AtColumn> key, Function<AtColumn, Object> values) {
    List<Object> out = new ArrayList<>();
    for (AtColumn column : key) {
      Object value = values.apply(column);
      if (value == null) {
        return null;
      }
      String text = Values.keyText(value);
      boolean exact = column.design().equals("decimal") || column.design().equals("long");
      out.add(
          exact && Numbers.isDecimalText(text)
              ? new BigDecimal(Numbers.trim(text)).stripTrailingZeros().toPlainString()
              : text);
    }
    return AtJson.write(out);
  }

  /** Whether two keys may be one, written in two ways. */
  private boolean similar(Object[] row, Object[] made, List<AtColumn> key) {
    for (AtColumn column : key) {
      String a = Values.keyText(sql.given(row, column)).stripTrailing();
      String b = Values.keyText(made[returned.indexOf(column)]).stripTrailing();
      boolean numbers =
          Numbers.isDecimalText(a)
              && Numbers.isDecimalText(b)
              && Double.parseDouble(a.strip()) == Double.parseDouble(b.strip());
      if (!numbers && !a.toLowerCase(Locale.ROOT).equals(b.toLowerCase(Locale.ROOT))) {
        return false;
      }
    }
    return true;
  }

  /** Whether the database gives the value back as it was written. */
  private static boolean plain(AtColumn column, Object value) {
    if (value instanceof Number n) {
      return Numbers.isIntegral(n);
    }
    String type = column.sqlType().toUpperCase(Locale.ROOT);
    boolean text = type.startsWith("TEXT") || type.startsWith("VARCHAR") || type.startsWith("CITEXT");
    return (text || column.design().equals("long")) && !FRACTION.matcher(value.toString()).matches();
  }
}
