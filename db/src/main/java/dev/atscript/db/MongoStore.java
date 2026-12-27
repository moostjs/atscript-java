package dev.atscript.db;

import com.mongodb.MongoBulkWriteException;
import com.mongodb.MongoException;
import com.mongodb.bulk.BulkWriteError;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.InsertManyOptions;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.result.UpdateResult;
import dev.atscript.db.MongoFilter.Plan;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.bson.Document;
import org.bson.types.Decimal128;

/** Stores rows as documents of a collection. */
final class MongoStore extends RowStore {
  /** The unique index on the primary key. */
  static final String PRIMARY = "atscript__unique___pk";

  private static final String COUNTERS = "__atscript_counters";
  private static final Pattern INDEX =
      Pattern.compile("index: (\\S+)(?: collation: .*)? dup key", Pattern.DOTALL);
  private static final int DUPLICATE = 11000;

  /** The validator of the collection refused a document. */
  private static final int INVALID = 121;

  /** The keys to look for, and the documents to change, in one question. */
  private static final int MAX_KEYS = 1000;

  private final MongoDatabase database;
  private final List<AtColumn> stored;

  /** The fields that are counted up. */
  private final List<AtColumn> counted;

  /** What tells rows apart: the primary key and every unique index. */
  private final List<List<AtColumn>> uniques = new ArrayList<>();

  /** The names objects are stored by, by their path. */
  private final Map<String, String> objects = new HashMap<>();

  /** Whose the related rows are that filters name. */
  private final Supplier<RowOwner> owner;

  MongoStore(AtTable table, MongoDatabase database, Supplier<RowOwner> owner) {
    super(table);
    this.owner = owner;
    this.database = database;
    this.stored =
        table.columns().values().stream().filter(c -> !c.derived() && !c.within()).toList();
    this.counted = stored.stream().filter(c -> "increment".equals(c.defaultKind())).toList();
    if (!keys.isEmpty()) {
      uniques.add(keys);
    }
    for (WriteLayout.Unique unique : table.writes().uniques) {
      uniques.add(table.columns(unique.fields()));
    }
    for (String path : table.objects().keySet()) {
      int depth = path.split("\\.").length;
      for (AtColumn column : table.below(path)) {
        String[] names = column.name().split("\\.");
        objects.put(path, String.join(".", List.of(names).subList(0, depth)));
        break;
      }
      objects.putIfAbsent(path, path);
    }
  }

  private MongoCollection<Document> documents() {
    return database.collection(table, true);
  }

  /** Runs a write; one that breaks a key is told by that key. */
  private <T> T writing(Supplier<T> write) {
    return database.ask(
        () -> {
          try {
            return write.get();
          } catch (MongoException e) {
            throw broken(e);
          }
        });
  }

  private RuntimeException broken(MongoException e) {
    Set<Integer> codes = Set.of(e.getCode());
    if (e instanceof MongoBulkWriteException bulk) {
      codes =
          bulk.getWriteConcernError() == null
              ? bulk.getWriteErrors().stream().map(BulkWriteError::getCode).collect(Collectors.toSet())
              : Set.of();
    }
    if (codes.contains(INVALID) && Set.of(INVALID, DUPLICATE).containsAll(codes)) {
      return RequestException.rule(String.valueOf(e.getMessage()), e);
    }
    if (!codes.equals(Set.of(DUPLICATE))) {
      return e;
    }
    Matcher index = INDEX.matcher(String.valueOf(e.getMessage()));
    return new ConstraintViolation(
        ConstraintViolation.Kind.UNIQUE, index.find() ? index.group(1) : null, List.of(), null, e);
  }

  // ── Documents ─────────────────────────────────────────────────────────────

  /** The document of a row. What the row leaves out is not there. */
  private Document document(Map<String, Object> row) {
    Document out = new Document();
    object(row, "", out);
    return out;
  }

  private void object(Map<String, Object> row, String prefix, Document out) {
    row.forEach(
        (name, value) -> {
          String path = prefix + name;
          AtColumn column = table.columns().get(path);
          if (column != null) {
            if (!column.derived()) {
              if (column.key() && value != null) {
                RowSql.checkKey(column, value);
              }
              out.put(last(column.name()), value(column, value, true));
            }
          } else if (table.objects().containsKey(path)) {
            if (value instanceof Map) {
              Document inside = new Document();
              object(Values.object(value), path + ".", inside);
              out.put(last(objects.get(path)), inside);
            } else {
              out.put(last(objects.get(path)), value);
            }
          }
        });
  }

  private static String last(String name) {
    return name.substring(name.lastIndexOf('.') + 1);
  }

  /** The value as it is stored. */
  private Object value(AtColumn column, Object value, boolean whole) {
    if (value == null) {
      return null;
    }
    if (column.encrypted()) {
      return database.cipher().seal(value);
    }
    if (column.point() && value instanceof List<?> point && point.size() == 2) {
      return new Document("type", "Point").append("coordinates", MongoValues.plain(point));
    }
    if (column.design().equals("decimal") && value instanceof Number n && whole) {
      return MongoValues.stored(column, Numbers.decimalText(n));
    }
    return MongoValues.stored(column, value);
  }

  @Override
  boolean repeats() {
    return true;
  }

  // ── Inserts ───────────────────────────────────────────────────────────────

  @Override
  void checkValues(List<Map<String, Object>> rows) {
    if (table.series() == null) {
      return;
    }
    for (AtColumn column : stored) {
      if (column.series()) {
        rows.forEach(row -> MongoValues.stored(column, row.get(column.path())));
      }
    }
  }

  @Override
  List<Object> insert(List<Map<String, Object>> rows, boolean ignore) {
    if (rows.isEmpty()) {
      return List.of();
    }
    List<Document> all = rows.stream().map(this::document).toList();
    if (table.versionColumn() != null) {
      String version = table.columns().get(table.versionColumn()).name();
      all.forEach(document -> document.putIfAbsent(version, 0));
    }
    if (ignore) {
      List<Object> ids = ignoring(all);
      number(rows, all);
      return ids;
    }
    count(all);
    number(rows, all);
    if (all.size() == 1 || table.series() != null || table.capped()) {
      store(all);
    } else {
      // (several documents are not stored as one: a refused one would leave those before it)
      database.transaction(
          () -> {
            store(all);
            return null;
          });
    }
    return all.stream().map(this::id).toList();
  }

  /** Tells the rows the number they were given, where it is not that of their primary key. */
  private void number(List<Map<String, Object>> rows, List<Document> all) {
    AtColumn own = table.toldId() == null ? null : table.columns().get(table.toldId());
    for (int i = 0; own != null && i < all.size(); i++) {
      Object value = MongoValues.read(own, MongoValues.at(all.get(i), own.name()));
      rows.get(i).putIfAbsent(own.path(), value);
    }
  }

  private void store(List<Document> all) {
    ClientSession session = database.session();
    writing(
        () -> {
          if (all.size() == 1) {
            return session == null
                ? documents().insertOne(all.get(0))
                : documents().insertOne(session, all.get(0));
          }
          return session == null
              ? documents().insertMany(all)
              : documents().insertMany(session, all);
        });
  }

  /** The id clients get: the value of a key of one field, else an object. */
  private Object id(Document document) {
    if (keys.isEmpty()) {
      return MongoValues.read(null, document.get("_id"));
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (AtColumn key : keys) {
      Object value = MongoValues.read(key, MongoValues.at(document, key.name()));
      if (value == null || keys.size() == 1) {
        return value;
      }
      out.put(key.path(), value);
    }
    return out;
  }

  private List<Object> ignoring(List<Document> all) {
    List<Object> out = new ArrayList<>();
    List<Integer> sent = new ArrayList<>();
    List<Set<String>> seen = new ArrayList<>();
    uniques.forEach(key -> seen.add(new HashSet<>()));
    for (int i = 0; i < all.size(); i++) {
      out.add(InsertIgnoring.CONFLICT);
      List<String> texts = new ArrayList<>();
      boolean taken = false;
      for (int k = 0; k < uniques.size(); k++) {
        String text = text(all.get(i), uniques.get(k));
        texts.add(text);
        taken |= text != null && seen.get(k).contains(text);
      }
      if (!taken) {
        for (int k = 0; k < uniques.size(); k++) {
          seen.get(k).add(texts.get(k));
        }
        sent.add(i);
      }
    }
    List<Document> rows = sent.stream().map(all::get).toList();
    count(rows);
    Set<Integer> there = database.session() == null ? tried(rows) : there(rows);
    if (database.session() != null) {
      List<Document> free = new ArrayList<>();
      for (int i = 0; i < rows.size(); i++) {
        if (!there.contains(i)) {
          free.add(rows.get(i));
        }
      }
      if (!free.isEmpty()) {
        store(free);
      }
    }
    for (int i = 0; i < rows.size(); i++) {
      if (!there.contains(i)) {
        out.set(sent.get(i), id(rows.get(i)));
      }
    }
    return out;
  }

  /** Stores the rows it can, and gives the places of the others. */
  private Set<Integer> tried(List<Document> rows) {
    Set<Integer> out = new HashSet<>();
    if (rows.isEmpty()) {
      return out;
    }
    writing(
        () -> {
          try {
            return documents().insertMany(rows, new InsertManyOptions().ordered(false));
          } catch (MongoBulkWriteException e) {
            if (!(broken(e) instanceof ConstraintViolation)) {
              throw e;
            }
            for (BulkWriteError error : e.getWriteErrors()) {
              out.add(error.getIndex());
            }
            return null;
          }
        });
    return out;
  }

  /** The places of rows with a key that is there. (A transaction would not outlive trying.) */
  private Set<Integer> there(List<Document> rows) {
    Set<Integer> out = new HashSet<>();
    for (List<AtColumn> key : uniques) {
      Map<String, List<Integer>> wanted = new LinkedHashMap<>();
      List<Document> filters = new ArrayList<>();
      for (int i = 0; i < rows.size(); i++) {
        String text = text(rows.get(i), key);
        if (text == null || out.contains(i)) {
          continue;
        }
        wanted.computeIfAbsent(text, one -> new ArrayList<>()).add(i);
        Document filter = new Document();
        for (AtColumn column : key) {
          filter.put(column.name(), MongoValues.at(rows.get(i), column.name()));
        }
        filters.add(filter);
      }
      Document shown = new Document();
      key.forEach(column -> shown.put(column.name(), 1));
      for (int from = 0; from < filters.size(); from += MAX_KEYS) {
        Document any =
            new Document("$or", filters.subList(from, Math.min(filters.size(), from + MAX_KEYS)));
        for (Document found :
            database.ask(
                () ->
                    documents()
                        .find(database.session(), any)
                        .projection(shown)
                        .into(new ArrayList<>()))) {
          out.addAll(wanted.getOrDefault(text(found, key), List.of()));
        }
      }
    }
    return out;
  }

  /** One text for the values of a key; null when one is missing: such keys are never the same. */
  private static String text(Document document, List<AtColumn> key) {
    List<Object> out = new ArrayList<>();
    for (AtColumn column : key) {
      Object value = MongoValues.at(document, column.name());
      if (value == null) {
        return null;
      }
      out.add(
          value instanceof Decimal128 n && n.isFinite()
              ? n.toString().startsWith("-0") && n.bigDecimalValue().signum() == 0
                  ? "0"
                  : n.bigDecimalValue().stripTrailingZeros().toPlainString()
              : MongoValues.read(column, value));
    }
    return Values.canonical(out);
  }

  // ── Counters ──────────────────────────────────────────────────────────────

  /** Gives the documents the next numbers where they have none. */
  private void count(List<Document> all) {
    for (AtColumn column : counted) {
      List<Document> without =
          all.stream()
              .filter(document -> MongoValues.at(document, column.name()) == null)
              .toList();
      if (without.isEmpty()) {
        continue;
      }
      long next = next(column, without.size());
      for (Document document : without) {
        Object number = value(column, next++, true);
        String[] names = column.name().split("\\.");
        Document at = document;
        for (int i = 0; i < names.length - 1; i++) {
          at = (Document) at.computeIfAbsent(names[i], one -> new Document());
        }
        at.put(names[names.length - 1], number);
      }
    }
  }

  /**
   * Takes some numbers. The counter goes on outside of the transaction: in it, every other one that
   * inserts rows would be in its way.
   */
  private long next(AtColumn column, int count) {
    Document id = new Document("_id", table.name() + "." + column.name());
    MongoCollection<Document> counters = database.collection(COUNTERS);
    Supplier<Document> advance =
        () ->
            counters.findOneAndUpdate(
                id,
                new Document("$inc", new Document("seq", count)),
                new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
    return database.ask(
        () -> {
          Document counter = advance.get();
          if (counter == null) {
            // (first the last number taken: others may be about to do the same)
            long last = Math.max(column.start() == null ? 0 : column.start().longValue() - 1, most(column));
            counters.updateOne(
                id,
                new Document("$max", new Document("seq", MongoValues.plain(last))),
                new UpdateOptions().upsert(true));
            counter = advance.get();
          }
          return ((Number) counter.get("seq")).longValue() - count + 1;
        });
  }

  private long most(AtColumn column) {
    List<Document> stages =
        List.of(
            new Document(
                "$group",
                new Document("_id", null).append("most", new Document("$max", "$" + column.name()))));
    ClientSession session = database.session();
    Document found =
        (session == null ? documents().aggregate(stages) : documents().aggregate(session, stages))
            .first();
    Object most = found == null ? null : found.get("most");
    if (most instanceof Long n && Math.abs(n) > Numbers.MAX_SAFE || most instanceof Decimal128) {
      throw RequestException.unavailable(
          column.path(),
          "@db.default.increment on \"" + column.path()
              + "\" cannot continue past 2^53 - 1 (the stored maximum is " + most + ")",
          "NOT_SUPPORTED");
    }
    return most instanceof Number n ? n.longValue() : 0;
  }

  // ── Changes ───────────────────────────────────────────────────────────────

  /** What a document is to get. Values are never read as expressions. */
  private static final class Update implements Change {
    final Document set = new Document();
    final Document add = new Document();
    final Document multiply = new Document();

    /** The document is all of {@link #set}, with these fields as they are stored. */
    List<String> kept;

    /** Whether an operator meets a field that may hold null, or a field within one that is not there. */
    boolean careful;

    @Override
    public void bump(AtColumn version) {
      add.put(version.name(), 1);
    }

    /** Null for a document that takes the place of the stored one just so. */
    List<Document> stages() {
      Document out = new Document();
      set.forEach((name, value) -> out.put(name, new Document("$literal", value)));
      operations(add, "$add", out);
      operations(multiply, "$multiply", out);
      if (kept == null) {
        return List.of(new Document("$set", out));
      }
      Map<String, List<String>> inside = new LinkedHashMap<>();
      for (String name : kept) {
        int dot = name.indexOf('.');
        if (dot < 0) {
          out.put(name, "$" + name);
        } else {
          inside.computeIfAbsent(name.substring(0, dot), top -> new ArrayList<>())
              .add(name.substring(dot + 1));
        }
      }
      inside.forEach((name, below) -> out.put(name, with(set.get(name), "$" + name, below)));
      return List.of(new Document("$replaceWith", out));
    }

    /** The object of a document with some of its fields as they are stored at {@code at}. */
    private static Document with(Object value, String at, List<String> kept) {
      Document out = new Document();
      Map<String, List<String>> inside = new LinkedHashMap<>();
      if (value instanceof Document object) {
        object.forEach((name, one) -> out.put(name, new Document("$literal", one)));
      }
      for (String name : kept) {
        int dot = name.indexOf('.');
        if (dot < 0) {
          // (none where there is none)
          out.put(name, at + "." + name);
        } else {
          inside.computeIfAbsent(name.substring(0, dot), top -> new ArrayList<>())
              .add(name.substring(dot + 1));
        }
      }
      inside.forEach(
          (name, below) ->
              out.put(
                  name,
                  with(((Document) value).get(name), at + "." + name, below)));
      return out;
    }

    private static void operations(Document of, String operator, Document out) {
      of.forEach(
          (name, by) ->
              out.put(
                  name, MongoExpr.of(operator, MongoExpr.of("$ifNull", "$" + name, 0), by)));
    }

    Document plain() {
      Document out = new Document();
      if (!set.isEmpty()) {
        out.put("$set", set);
      }
      if (!add.isEmpty()) {
        out.put("$inc", add);
      }
      if (!multiply.isEmpty()) {
        out.put("$mul", multiply);
      }
      return out;
    }
  }

  @Override
  Change replace(Map<String, Object> row, Set<String> left) {
    Update out = new Update();
    WriteLayout layout = table.writes();
    out.kept = new ArrayList<>();
    out.set.putAll(document(row));
    // (null is one left out: the document keeps its own)
    out.set.remove("_id", null);
    for (AtColumn column : stored) {
      if (column.path().indexOf('.') < 0 && layout.count.contains(column.path())) {
        out.set.remove(column.name());
        out.add.put(column.name(), 1);
      }
    }
    // (an object is no column of its own)
    Set<String> stays = new HashSet<>(layout.insertOnly);
    stays.addAll(left);
    for (String path : stays) {
      AtColumn column = table.columns().get(path);
      String name = column == null ? objects.getOrDefault(path, path) : column.name();
      out.set.remove(name);
      out.kept.add(name);
    }
    return out;
  }

  @Override
  Change patch(RowPatch patch, Map<String, List<Object>> arrays) {
    Update out = new Update();
    patch.values.forEach(
        (path, value) -> {
          AtColumn column = table.columns().get(path);
          String name = column == null ? objects.getOrDefault(path, path) : column.name();
          out.careful |= name.indexOf('.') > 0;
          if (column == null && value instanceof Map) {
            Document inside = new Document();
            object(Values.object(value), path + ".", inside);
            out.set.put(name, inside);
          } else {
            out.set.put(name, value(column, value, true));
          }
        });
    arrays.forEach(
        (path, list) -> {
          AtColumn column = table.columns().get(path);
          if (idle(column, patch.arrays.get(path))) {
            return;
          }
          out.careful |= path.indexOf('.') > 0;
          out.set.put(column.name(), value(column, list, true));
        });
    patch.ops.forEach(
        (path, op) -> {
          AtColumn column = table.columns().get(path);
          out.careful |= column.optional() || path.indexOf('.') > 0;
          (op.multiply() ? out.multiply : out.add)
              .put(column.name(), value(column, op.operand(), true));
        });
    return out;
  }

  /** Whether the operators on a list have nothing to do, whatever is in it. */
  private static boolean idle(AtColumn column, Map<String, Object> ops) {
    boolean keyed = !TypeShape.itemKeys(column.type()).isEmpty();
    return ops.entrySet().stream()
        .allMatch(
            op ->
                !(op.getValue() instanceof List<?> items)
                    || items.isEmpty()
                    || op.getKey().equals("$update") && !keyed);
  }

  /** Finds the rows to write; null when there is none. Conditions on related rows are met first. */
  private Document target(Map<String, Object> filter, boolean one) {
    Plan plan = plan(filter);
    if (plan.stages() == null) {
      return plan.match();
    }
    List<Document> stages = new ArrayList<>(plan.stages());
    if (one) {
      stages.add(new Document("$limit", 1));
    }
    stages.add(new Document("$project", new Document("_id", 1)));
    ClientSession session = database.session();
    List<Object> ids = new ArrayList<>();
    database
        .ask(
            () ->
                (session == null
                        ? documents().aggregate(stages)
                        : documents().aggregate(session, stages))
                    .into(new ArrayList<>()))
        .forEach(document -> ids.add(document.get("_id")));
    if (ids.isEmpty()) {
      return null;
    }
    // (what the row itself has to hold is asked again: it may have changed since it was found)
    List<Document> all = new ArrayList<>();
    all.add(new Document("_id", new Document("$in", ids)));
    for (Map<String, Object> part : parts(filter)) {
      Plan own = plan(part);
      if (own.stages() == null && !own.match().isEmpty()) {
        all.add(own.match());
      }
    }
    return all.size() == 1 ? all.get(0) : new Document("$and", all);
  }

  private Plan plan(Map<String, Object> filter) {
    return MongoFilter.plan(table, MongoFilter.where(filter, ReadRules.ALL), owner);
  }

  @Override
  Applied apply(
      Change change, Map<String, Object> filter, AtColumn version, Object expected,
      boolean returnKeys) {
    Document target = target(filter, true);
    if (target != null && expected != null) {
      target =
          new Document(
              "$and",
              List.of(target, new Document(version.name(), MongoValues.plain(expected))));
    }
    List<Map<String, Object>> found =
        returnKeys && target != null
            ? find(keys, filter, true, true).stream().map(this::filter).toList()
            : List.of();
    Update update = (Update) change;
    if (target != null
        && update.kept == null
        && update.set.isEmpty()
        && update.add.isEmpty()
        && update.multiply.isEmpty()) {
      long there = count(filter);
      return new Applied(there, 0, there > 0 ? found : List.of());
    }
    UpdateResult result = target == null ? null : write(update, target, false);
    long matched = result == null ? 0 : result.getMatchedCount();
    return new Applied(
        matched, result == null ? 0 : result.getModifiedCount(), matched > 0 ? found : List.of());
  }

  @Override
  Applied applyAll(Change change, Map<String, Object> filter) {
    Document target = target(filter, false);
    if (target == null) {
      return new Applied(0, 0, List.of());
    }
    UpdateResult result = write((Update) change, target, true);
    return new Applied(result.getMatchedCount(), result.getModifiedCount(), List.of());
  }

  @Override
  List<Object[]> pick(Map<String, Object> filter, List<Sorting.Key> order, Long limit) {
    return new MongoRows(table, database, owner)
        .find(keys, List.of(), MongoFilter.where(filter, ReadRules.ALL), order, limit, null)
        .cells();
  }

  private UpdateResult write(Update update, Document target, boolean many) {
    ClientSession session = database.session();
    MongoCollection<Document> documents = documents();
    return writing(
        () -> {
          if (update.kept != null && update.kept.isEmpty() && update.add.isEmpty()) {
            return session == null
                ? documents.replaceOne(target, update.set)
                : documents.replaceOne(session, target, update.set);
          }
          if (update.kept != null || update.careful) {
            List<Document> stages = update.stages();
            if (many) {
              return session == null
                  ? documents.updateMany(target, stages)
                  : documents.updateMany(session, target, stages);
            }
            return session == null
                ? documents.updateOne(target, stages)
                : documents.updateOne(session, target, stages);
          }
          Document plain = update.plain();
          if (many) {
            return session == null
                ? documents.updateMany(target, plain)
                : documents.updateMany(session, target, plain);
          }
          return session == null
              ? documents.updateOne(target, plain)
              : documents.updateOne(session, target, plain);
        });
  }

  @Override
  long remove(Map<String, Object> filter) {
    Document target = target(filter, true);
    ClientSession session = database.session();
    return target == null
        ? 0
        : writing(
                () ->
                    session == null
                        ? documents().deleteOne(target)
                        : documents().deleteOne(session, target))
            .getDeletedCount();
  }

  @Override
  long removeAll(Map<String, Object> filter) {
    Document target = target(filter, false);
    ClientSession session = database.session();
    return target == null
        ? 0
        : writing(
                () ->
                    session == null
                        ? documents().deleteMany(target)
                        : documents().deleteMany(session, target))
            .getDeletedCount();
  }

  // ── Reads ─────────────────────────────────────────────────────────────────

  @Override
  long count(Map<String, Object> filter) {
    return new MongoRows(table, database, owner).count(MongoFilter.where(filter, ReadRules.ALL));
  }

  @Override
  Object value(AtColumn column, Object cell) {
    return cell;
  }

  @Override
  List<Object[]> find(
      List<AtColumn> columns, Map<String, Object> filter, boolean one, boolean locked) {
    return new MongoRows(table, database, owner)
        .find(
            columns,
            List.of(),
            MongoFilter.where(filter, ReadRules.ALL),
            List.of(),
            one ? 1L : null,
            null)
        .cells();
  }
}
