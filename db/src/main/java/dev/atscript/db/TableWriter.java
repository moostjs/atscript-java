package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.ValidationException;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.time.Clock;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Answers the write requests of a table: POST inserts, PUT replaces, PATCH updates and DELETE
 * removes rows. Takes bodies as plain JSON values.
 *
 * <p>Rows may hold rows of related tables, as deep as {@code @db.depth.limit} of the model says:
 * they are written in the same transaction.
 *
 * <p>For a view marked {@code @db.view.writable} it writes the rows of its table. Bodies may be rows
 * of the view: what the view adds to those of the table is left out.
 *
 * <p>Every method throws {@link RequestException} for a request that is refused and {@link
 * ValidationException} for a row that does not match its type. Nothing is stored then.
 */
public final class TableWriter {
  private final AtTable table;
  private final Database database;
  private final Clock clock;
  private final RowWriter writer;
  private final RowKeys keys;
  private final RowStore store;

  /** The view the rows are read through, or null. */
  private final RowSource view;

  /** Whether the application itself writes. */
  private final boolean own;

  /**
   * @throws IllegalArgumentException for a view that writes to no table, or sealed fields without a key
   */
  public TableWriter(AtTable table, Database database) {
    this(table, database, null);
  }

  /**
   * {@code ids} tells the ids rows have now by those clients send, to remove them; null where ids do
   * not change.
   *
   * @throws IllegalArgumentException as {@link #TableWriter(AtTable, Database)}
   */
  public TableWriter(AtTable table, Database database, RowIdResolver ids) {
    this(table, database, Clock.systemUTC(), () -> UUID.randomUUID().toString(), ids, false);
  }

  TableWriter(AtTable read, Database database, Clock clock, Supplier<String> uuids) {
    this(read, database, clock, uuids, null, false);
  }

  /** One for the application itself. */
  static TableWriter own(
      AtTable table, Database database, Clock clock, Supplier<String> uuids) {
    return new TableWriter(table, database, clock, uuids, null, true);
  }

  private TableWriter(
      AtTable read, Database database, Clock clock, Supplier<String> uuids, RowIdResolver ids,
      boolean own) {
    this.own = own;
    this.view = read.entry() == null ? null : RowSource.of(read, database);
    AtTable table = view == null ? read : read.entry();
    String problem = RowWriter.problem(table, database);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    this.table = table;
    this.database = database;
    this.clock = clock;
    this.writer = new RowWriters(database, clock, uuids, own).of(table);
    this.keys = new RowKeys(table, ids);
    this.store = writer.store();
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /**
   * {@code POST /}: stores one row or a list of them, and answers with their ids. {@code
   * ?$onConflict=ignore} leaves out rows whose key is taken.
   */
  public Map<String, Object> insert(Object body, String query, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.INSERT);
    boolean ignore = ignoresConflicts(query);
    List<Map<String, Object>> rows = rows(body, WriteAction.INSERT, reads, writes);
    insertOnly(
        ignore
            ? InsertOnly.Write.IGNORE
            : writes.check() == null ? null : InsertOnly.Write.READ_BACK);
    boolean many = body instanceof List;
    Level level = new Level(reads, 0, clock.millis());
    writer.prepareInsert(rows, level, ignore);
    if (writer.checks().in(rows)) {
      InsertOnly.check(table, InsertOnly.Write.NESTED, "");
    }
    // (MongoDB stores no such rows in a transaction)
    boolean single =
        table.series() != null
            || writes.check() == null
            && (writes.guard() == null || table.capped())
            && (!ignore || rows.size() < 2)
            && !writer.checks().in(rows);
    Supplier<List<Object>> insert =
        () -> {
          // (writing changes the rows, and may have to start again)
          List<Map<String, Object>> fresh =
              single || !store.repeats()
                  ? rows
                  : rows.stream().map(row -> Values.object(Values.copy(row))).toList();
          guard(writes, WriteAction.INSERT, rows, List.of(), ignore);
          RowWriter.Stored stored = writer.insert(fresh, level, ignore);
          check(writes, WriteAction.INSERT, filters(stored.ids()));
          return told(stored);
        };
    List<Object> ids = single ? insert.get() : database.transaction(insert);
    if (ignore) {
      return many ? conflicts(ids) : conflict(ids.get(0));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    if (many) {
      out.put("insertedCount", ids.size());
      out.put("insertedIds", ids);
    } else if (ids.get(0) != null) {
      out.put("insertedId", ids.get(0));
    }
    return out;
  }

  /** {@code PUT /}: puts rows in place of those with the same keys. */
  public Map<String, Object> replace(Object body, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REPLACE);
    List<Map<String, Object>> rows = rows(body, WriteAction.REPLACE, reads, writes);
    insertOnly(InsertOnly.Write.UPDATE);
    List<RowWriter.Item> items = items(body, rows);
    Set<String> kept = writes.kept();
    if (!kept.isEmpty()) {
      Set<String> fields = table.kept(kept);
      items.forEach(item -> item.leave(fields));
    }
    Level level = new Level(reads, 0, clock.millis());
    writer.prepareReplace(items, level);
    boolean check = writes.check() != null;
    return change(
        body,
        items,
        WriteAction.REPLACE,
        writes,
        items.size() != 1,
        given -> writer.replace(given, level, check));
  }

  /** {@code PATCH /}: changes the named fields of the rows with the same keys. */
  public Map<String, Object> update(Object body, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.UPDATE);
    List<Map<String, Object>> rows = rows(body, WriteAction.UPDATE, reads, writes);
    insertOnly(InsertOnly.Write.UPDATE);
    List<RowWriter.Item> items = items(body, rows);
    Level level = new Level(reads, 0, clock.millis());
    writer.prepareUpdate(items, level);
    boolean check = writes.check() != null;
    return change(
        body,
        items,
        WriteAction.UPDATE,
        writes,
        items.size() != 1 || writer.readsFirst(items.get(0)),
        given -> writer.update(given, level, check));
  }

  /** {@code DELETE /<id>}: removes the row a single value addresses. {@code id} is decoded. */
  public Map<String, Object> remove(String id, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REMOVE);
    insertOnly(InsertOnly.Write.REMOVE);
    return remove(keys.of(id, RowIdUse.Purpose.REMOVE, reads), reads);
  }

  /** {@code DELETE /?a=1&b=2}: removes the row the fields of a key address. */
  public Map<String, Object> removeByKey(String query, ReadRules reads, WriteRules writes) {
    writes.allow(WriteAction.REMOVE);
    Map<String, String> fields = RowKeys.formFields(query == null ? "" : query);
    insertOnly(InsertOnly.Write.REMOVE);
    return remove(keys.of(fields, RowIdUse.Purpose.REMOVE, reads), reads);
  }

  /**
   * Refuses a write that a table whose rows are only inserted does not take; null for one that all
   * take.
   */
  void insertOnly(InsertOnly.Write write) {
    if (write != null) {
      InsertOnly.check(table, write, "");
    }
    if (table.insertOnly() && database.inTransaction()) {
      InsertOnly.check(table, InsertOnly.Write.TRANSACTION, "");
    }
  }

  // ── Bodies ────────────────────────────────────────────────────────────────

  private static boolean ignoresConflicts(String query) {
    Map<String, Object> controls;
    try {
      controls =
          Values.object(
              QueryUrl.parseUrl(OneQuery.split(query == null ? "" : query).controls())
                  .get("controls"));
    } catch (QuerySyntaxException e) {
      throw RequestException.invalidQuery("", "Malformed query string: " + e.getMessage());
    }
    for (String control : controls.keySet()) {
      if (!control.equals("$onConflict")) {
        throw RequestException.invalidQuery(
            control, "Unsupported control \"" + control + "\" on insert");
      }
    }
    Object mode = controls.get("$onConflict");
    if (mode != null && !mode.equals("error") && !mode.equals("ignore")) {
      throw RequestException.invalidQuery(
          "$onConflict",
          "$onConflict must be \"error\" or \"ignore\", got " + AtJson.write(mode));
    }
    return "ignore".equals(mode);
  }

  /** The rows of a body, as objects of their own. */
  private List<Map<String, Object>> rows(
      Object body, WriteAction action, ReadRules reads, WriteRules writes) {
    boolean many = body instanceof List;
    List<?> given = many ? (List<?>) body : Collections.singletonList(body);
    for (int i = 0; i < given.size(); i++) {
      if (!(given.get(i) instanceof Map)) {
        throw RequestException.badRequest(
            many ? "[" + i + "]" : "", "Expected an object", "EXPECTED_OBJECT", null);
      }
    }
    List<Map<String, Object>> out = new ArrayList<>(given.size());
    given.forEach(row -> out.add(Values.object(Values.copy(row))));
    if (view != null) {
      out.forEach(row -> row.keySet().removeAll(view.table.own()));
    }
    if (reads != ReadRules.ALL && !writes.takesHidden()) {
      out.forEach(row -> refuseHidden(row, "", reads));
    }
    Set<String> sent =
        action == WriteAction.UPDATE && !own ? OpLimits.named(table, out) : Set.of();
    if (writes != WriteRules.ALL) {
      WriteMode mode =
          switch (action) {
            case INSERT -> WriteMode.INSERT;
            case REPLACE -> WriteMode.REPLACE;
            default -> WriteMode.PATCH;
          };
      writer.normalize(out, mode);
      out.replaceAll(row -> incoming(writes, action, row));
    }
    if (!sent.isEmpty()) {
      // (one the rules have added is the server's, one they took out is gone)
      Set<String> written = OpLimits.named(table, out);
      sent.stream()
          .filter(written::contains)
          .filter(
              path -> OpLimits.writeOnly(table, path) || !writes.reads(path, reads))
          .findFirst()
          .ifPresent(
              path -> {
                throw unreadable(path);
              });
    }
    return out;
  }

  private static RequestException unreadable(String path) {
    return RequestException.badRequest(
        path,
        "$inc, $dec and $mul are not permitted on \"" + path
            + "\": it has a limit and cannot be read",
        "FIELD_OP_UNREADABLE",
        Map.of("field", path));
  }

  private Map<String, Object> incoming(
      WriteRules writes, WriteAction action, Map<String, Object> row) {
    Map<String, Object> set = writes.incoming(action, JavaValues.sent(table, row));
    return Values.object(Values.copy(JavaValues.row(table, set)));
  }

  /** A field hidden from the client is no field to write either. */
  private void refuseHidden(Object value, String path, ReadRules reads) {
    if (value instanceof List<?> items) {
      items.forEach(item -> refuseHidden(item, path, reads));
    } else if (value instanceof Map<?, ?> object) {
      object.forEach(
          (name, item) -> {
            // (an operator, or the version)
            boolean field = !((String) name).startsWith("$");
            String at = !field ? path : path.isEmpty() ? (String) name : path + "." + name;
            if (field && !reads.visible(at)) {
              throw RequestException.unknownField(at);
            }
            if (!name.equals("$cas")) {
              refuseHidden(item, at, reads);
            }
          });
    }
  }

  private List<RowWriter.Item> items(Object body, List<Map<String, Object>> rows) {
    List<RowWriter.Item> out = new ArrayList<>(rows.size());
    for (int i = 0; i < rows.size(); i++) {
      RowWriter.Item item = new RowWriter.Item();
      item.row = rows.get(i);
      item.expected = expectedVersion(item.row, body instanceof List ? "[" + i + "]." : "");
      item.at = rows.size() > 1 ? "[" + i + "]." : "";
      out.add(item);
    }
    return out;
  }

  /** Takes the version a client read out of its row: {@code version}, or {@code $cas}. */
  private Object expectedVersion(Map<String, Object> row, String at) {
    AtColumn version = writer.version();
    boolean cas = row.containsKey("$cas");
    Object expected = RowWriter.takeCas(row, version, at);
    if (version == null) {
      return null;
    }
    String field = version.path();
    if (!(row.get(field) instanceof Number read) || !Double.isFinite(read.doubleValue())) {
      if (cas) {
        row.remove(field);
      }
      return expected;
    }
    row.remove(field);
    if (!cas) {
      return RowWriter.integer(read, field, "");
    }
    if (!Values.same(read, expected)) {
      throw RequestException.invalidQuery(
          at + "$cas", "Ambiguous version: \"" + field + "\" and \"$cas." + field + "\" differ");
    }
    return expected;
  }

  // ── Statements ────────────────────────────────────────────────────────────

  private Map<String, Object> change(
      Object body,
      List<RowWriter.Item> items,
      WriteAction action,
      WriteRules writes,
      boolean several,
      Function<List<RowWriter.Item>, RowWriter.Changed> write) {
    boolean nested = writer.checks().in(items.stream().map(item -> item.row).toList());
    boolean together =
        several || nested || writes.check() != null || writes.guard() != null;
    Supplier<RowWriter.Changed> run =
        () -> {
          guard(writes, action, rowsOf(items), items, false);
          RowWriter.Changed changed =
              write.apply(
                  together && store.repeats()
                      ? items.stream().map(RowWriter.Item::copy).toList()
                      : items);
          check(writes, action, changed.keys());
          return changed;
        };
    RowWriter.Changed changed = together ? database.transaction(run) : run.get();
    if (changed.count() == 0 && !(body instanceof List) && items.get(0).expected != null) {
      Object current = writer.versionOf(items.get(0));
      throw current == null
          ? RequestException.notFound()
          : RequestException.versionMismatch(current);
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("matchedCount", changed.count());
    out.put("modifiedCount", changed.modified());
    return out;
  }

  private Map<String, Object> remove(List<Map<String, Object>> candidates, ReadRules reads) {
    // (the first key that addresses a row wins, as when reading one)
    for (Map<String, Object> key : candidates) {
      long removed =
          view == null || reads.scope() == null
              ? writer.remove(key, reads)
              : removeSeen(key, reads);
      if (removed > 0) {
        return Map.of("deletedCount", removed);
      }
    }
    throw RequestException.notFound();
  }

  /** The scope is about the rows of the view, and may name what only those have. */
  private long removeSeen(Map<String, Object> key, ReadRules reads) {
    return database.transaction(
        () -> {
          // (first, or the row could be moved out of the scope after it was seen)
          writer.lock(key);
          return removeOne(key, reads);
        });
  }

  private long removeOne(Map<String, Object> key, ReadRules reads) {
    List<AtColumn> id = view.table.columns(table.primaryKey());
    List<Map<String, Object>> seen =
        view.find(id, List.of(), view.where(key, reads), List.of(), 1L, null).rows();
    if (seen.isEmpty()) {
      return 0;
    }
    Map<String, Object> both = new LinkedHashMap<>(key);
    both.putAll(seen.get(0));
    return writer.remove(both, ReadRules.ALL);
  }

  // ── Before the write ──────────────────────────────────────────────────────

  private static List<Map<String, Object>> rowsOf(List<RowWriter.Item> items) {
    return items.stream().map(item -> item.row).toList();
  }

  private void guard(
      WriteRules writes,
      WriteAction action,
      List<Map<String, Object>> rows,
      List<RowWriter.Item> items,
      boolean ignores) {
    WriteRules.Guard guard = writes.guard();
    if (guard == null) {
      return;
    }
    List<Map<String, Object>> keys = items.stream().map(item -> item.key).distinct().toList();
    guard.check(
        new WriteRules.Writing() {
          @Override
          public WriteAction action() {
            return action;
          }

          @Override
          public List<Map<String, Object>> rows() {
            return rows;
          }

          @Override
          public boolean ignoresConflicts() {
            return ignores;
          }

          @Override
          public boolean undone() {
            return table.series() == null && database.undoes();
          }

          @Override
          public int targets() {
            return keys.size();
          }

          @Override
          public long matching(Map<String, Object> condition) {
            return counted(keys, table.gate().scope(condition));
          }

          @Override
          public List<WriteRules.Referred> referred() {
            return writer.referred(rows, items);
          }
        });
  }

  /** How many of the rows with some keys meet a condition. */
  private long counted(List<Map<String, Object>> keys, Map<String, Object> condition) {
    if (keys.isEmpty()) {
      return 0;
    }
    Map<String, Object> any = keys.size() == 1 ? keys.get(0) : Map.of("$or", keys);
    return store.count(condition.isEmpty() ? any : Map.of("$and", List.of(any, condition)));
  }

  // ── After the write ───────────────────────────────────────────────────────

  /** The filters of rows by the ids an insert gave. */
  /** The ids an answer gives. */
  private List<Object> told(RowWriter.Stored stored) {
    String field = table.toldId();
    if (field == null) {
      return stored.ids();
    }
    List<Object> out = new ArrayList<>(stored.ids());
    for (int i = 0; i < out.size(); i++) {
      Object own = stored.rows().get(i).get(field);
      if (own != null && out.get(i) != InsertIgnoring.CONFLICT) {
        out.set(i, own);
      }
    }
    return out;
  }

  private List<Map<String, Object>> filters(List<Object> ids) {
    List<Map<String, Object>> out = new ArrayList<>();
    if (table.primaryKey().isEmpty()) {
      return out;
    }
    for (Object id : ids) {
      if (id instanceof Map) {
        out.add(Values.object(id));
      } else if (id != null && id != InsertIgnoring.CONFLICT) {
        out.add(Map.of(table.primaryKey().get(0), id));
      }
    }
    return out;
  }

  private void check(WriteRules writes, WriteAction action, List<Map<String, Object>> stored) {
    WriteRules.Check check = writes.check();
    if (check == null) {
      return;
    }
    if (store.keys.isEmpty()) {
      throw new IllegalStateException(
          table.name() + " has no primary key: writes cannot be checked");
    }
    List<Map<String, Object>> rows = stored.stream().distinct().toList();
    check.check(
        new WriteRules.Written() {
          @Override
          public WriteAction action() {
            return action;
          }

          @Override
          public List<Map<String, Object>> rows() {
            return rows;
          }

          @Override
          public long matching(Map<String, Object> condition) {
            Map<String, Object> scope = table.gate().scope(condition);
            return rows.isEmpty()
                ? 0
                : store.count(Map.of("$and", List.of(Map.of("$or", rows), scope)));
          }
        });
  }

  private static Map<String, Object> conflict(Object id) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (id != InsertIgnoring.CONFLICT && id != null) {
      out.put("insertedId", id);
    }
    out.put("conflict", id == InsertIgnoring.CONFLICT);
    return out;
  }

  private static Map<String, Object> conflicts(List<Object> ids) {
    List<Object> stored = new ArrayList<>();
    List<Integer> inserted = new ArrayList<>();
    List<Integer> conflicts = new ArrayList<>();
    for (int i = 0; i < ids.size(); i++) {
      if (ids.get(i) == InsertIgnoring.CONFLICT) {
        conflicts.add(i);
      } else {
        inserted.add(i);
        stored.add(ids.get(i));
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("insertedCount", stored.size());
    out.put("insertedIds", stored);
    out.put("inserted", inserted);
    out.put("conflicts", conflicts);
    return out;
  }
}
