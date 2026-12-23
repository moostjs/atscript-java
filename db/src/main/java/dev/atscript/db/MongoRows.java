package dev.atscript.db;

import com.mongodb.client.AggregateIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Collation;
import com.mongodb.client.model.CollationStrength;
import com.mongodb.client.model.CountOptions;
import dev.atscript.db.GeoSearch.Near;
import dev.atscript.db.MongoFilter.Plan;
import dev.atscript.db.MongoSearchIndex.MongoMatch;
import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Search;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.bson.Document;

/** Reads the documents of one collection. */
final class MongoRows extends RowSource {
  private static final String FLAG = "__atscript_nulls_";
  private static final String NUMBER = "__atscript_rn";
  private static final String DISTANCE = "__atscript_distance";

  /** A field of the documents, with those inside of it by the names they are stored by. */
  private static final class Field {
    final String name;
    final AtColumn column;
    final Map<String, Field> fields = new LinkedHashMap<>();

    Field(String name, AtColumn column) {
      this.name = name;
      this.column = column;
    }
  }

  private final MongoDatabase database;
  private final Field root = new Field("", null);
  /** The fields from the top one down to that of each column. */
  private final Map<AtColumn, List<Field>> around = new LinkedHashMap<>();

  private final Map<String, Field> objects;

  MongoRows(AtTable table, MongoDatabase database) {
    super(table);
    this.database = database;
    Map<String, Field> known = new LinkedHashMap<>();
    for (AtColumn column : table.columns().values()) {
      String[] names = column.name().split("\\.");
      String[] path = column.path().split("\\.");
      List<Field> all = new ArrayList<>();
      Field at = root;
      for (int i = 0; i < path.length; i++) {
        String here = String.join(".", List.of(path).subList(0, i + 1));
        String name = path[i];
        // (an object is no column)
        Field next =
            known.computeIfAbsent(here, one -> new Field(name, table.columns().get(one)));
        at.fields.putIfAbsent(names[i], next);
        all.add(next);
        at = next;
      }
      around.put(column, all);
    }
    objects = known;
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  @Override
  Condition where(Map<String, Object> filter, ReadRules rules, Map<String, Object> scope) {
    return MongoFilter.where(filter, rules).and(MongoFilter.where(scope, ReadRules.ALL));
  }

  @Override
  Condition found(Search search, Condition where) {
    return search.match() == null
        ? where
        : MongoFilter.made(((MongoMatch) search.match()).condition()).and(where);
  }

  @Override
  Condition matching(List<AtColumn> columns, List<List<Object>> keys) {
    if (columns.size() == 1) {
      List<Object> values = new ArrayList<>(keys.size());
      keys.forEach(key -> values.add(stored(columns.get(0), key.get(0))));
      return MongoFilter.made(new Document(columns.get(0).name(), new Document("$in", values)));
    }
    List<Document> rows = new ArrayList<>(keys.size());
    for (List<Object> key : keys) {
      Document row = new Document();
      for (int i = 0; i < key.size(); i++) {
        row.put(columns.get(i).name(), stored(columns.get(i), key.get(i)));
      }
      rows.add(row);
    }
    return MongoFilter.made(new Document("$or", rows));
  }

  private Object stored(AtColumn column, Object value) {
    return MongoValues.stored(column, column.kinds().convert(value));
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  /** Whether a row without a value is to be where the database does not put it: it has them first. */
  private static boolean placed(Key key) {
    return key.nullsFirst() != null && key.nullsFirst() == key.descending();
  }

  /** The fields to order by. A flag stands before one that {@link #placed} is said of. */
  private static Document order(List<Key> keys) {
    Document out = new Document();
    for (int i = 0; i < keys.size(); i++) {
      Key key = keys.get(i);
      if (placed(key)) {
        out.put(FLAG + i, key.nullsFirst() ? -1 : 1);
      }
      out.putIfAbsent(key.column().name(), key.descending() ? -1 : 1);
    }
    return out;
  }

  /** The stage that makes the flags, or null when there are none. */
  private static Document flags(List<Key> keys) {
    Document out = new Document();
    for (int i = 0; i < keys.size(); i++) {
      if (placed(keys.get(i))) {
        List<Object> value = new ArrayList<>();
        value.add("$" + keys.get(i).column().name());
        value.add(null);
        List<Object> none = new ArrayList<>();
        none.add(new Document("$ifNull", value));
        none.add(null);
        out.put(FLAG + i, new Document("$eq", none));
      }
    }
    return out.isEmpty() ? null : new Document("$addFields", out);
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  private MongoCollection<Document> documents() {
    return database.collection(table);
  }

  private static Collation collation(Plan plan) {
    return plan.collation() == null
        ? null
        : Collation.builder()
            .locale("en")
            .collationStrength(CollationStrength.fromInt(plan.collation().getInteger("strength")))
            .build();
  }

  @Override
  long count(Condition where) {
    Plan plan = MongoFilter.plan(table, where);
    return database.ask(
        () -> {
          if (plan.stages() == null) {
            CountOptions options = new CountOptions().collation(collation(plan));
            return database.session() == null
                ? documents().countDocuments(plan.match(), options)
                : documents().countDocuments(database.session(), plan.match(), options);
          }
          List<Document> stages = new ArrayList<>(plan.stages());
          stages.add(new Document("$count", "count"));
          Document count = pipeline(stages).first();
          return count == null ? 0L : ((Number) count.get("count")).longValue();
        });
  }

  private AggregateIterable<Document> pipeline(List<Document> stages) {
    return (database.session() == null
            ? documents().aggregate(stages)
            : documents().aggregate(database.session(), stages))
        .allowDiskUse(true);
  }

  @Override
  Found find(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, List<Key> order, Long limit,
      Long skip) {
    List<AtColumn> columns = with(shown, keys);
    Plan plan = MongoFilter.plan(table, where);
    Document flags = flags(order);
    Document fields = projection(columns);
    if (plan.stages() == null && flags == null) {
      return found(
          shown,
          columns,
          database.ask(
              () -> {
                FindIterable<Document> rows =
                    database.session() == null
                        ? documents().find(plan.match())
                        : documents().find(database.session(), plan.match());
                rows.collation(collation(plan)).projection(fields).sort(order(order));
                if (skip != null) {
                  rows.skip(Math.toIntExact(skip));
                }
                if (limit != null) {
                  // (one more than there can be: all come in one answer)
                  rows.limit(Math.toIntExact(Math.min(limit, Integer.MAX_VALUE)))
                      .batchSize((int) Math.min(limit + 1, Integer.MAX_VALUE));
                }
                return rows.into(new ArrayList<>());
              }));
    }
    List<Document> stages = stages(plan);
    if (flags != null) {
      stages.add(flags);
    }
    if (!order.isEmpty()) {
      stages.add(new Document("$sort", order(order)));
    }
    return found(shown, columns, run(plan, page(stages, columns, limit, skip)));
  }

  private List<Document> stages(Plan plan) {
    return new ArrayList<>(
        plan.stages() != null
            ? plan.stages()
            : plan.match().isEmpty()
                ? List.of()
                : List.of(new Document("$match", plan.match())));
  }

  private List<Document> run(Plan plan, List<Document> stages) {
    return database.ask(
        () -> pipeline(stages).collation(collation(plan)).into(new ArrayList<>()));
  }

  @Override
  Found find(List<AtColumn> shown, List<AtColumn> keys, Page page, Long limit, Long skip) {
    Condition where = found(page.search(), page.where());
    if (!page.best()) {
      return find(shown, keys, where, page.order(), limit, skip);
    }
    List<AtColumn> columns = with(shown, keys);
    Plan plan = MongoFilter.plan(table, where);
    List<Document> stages = stages(plan);
    stages.addAll(((MongoMatch) page.search().match()).order());
    return found(shown, columns, run(plan, page(stages, columns, limit, skip)));
  }

  private List<Document> page(
      List<Document> stages, List<AtColumn> columns, Long limit, Long skip) {
    if (skip != null && skip > 0) {
      stages.add(new Document("$skip", skip));
    }
    if (limit != null) {
      stages.add(new Document("$limit", limit));
    }
    Document fields = projection(columns);
    if (fields != null) {
      stages.add(new Document("$project", fields));
    }
    return stages;
  }

  @Override
  Found findOfEach(
      List<AtColumn> by, List<AtColumn> shown, List<AtColumn> keys, Condition where,
      List<Key> order, Long limit, Long skip) {
    List<AtColumn> columns = with(shown, keys);
    Plan plan = MongoFilter.plan(table, where);
    List<Document> stages = stages(plan);
    Document flags = flags(order);
    if (flags != null) {
      stages.add(flags);
    }
    Document group = new Document();
    for (int i = 0; i < by.size(); i++) {
      group.put("k" + i, "$" + by.get(i).name());
    }
    stages.add(
        new Document(
            "$setWindowFields",
            new Document("partitionBy", group)
                .append("sortBy", order.isEmpty() ? new Document("_id", 1) : order(order))
                .append(
                    "output",
                    new Document(
                        NUMBER,
                        // ($documentNumber takes one field to order by)
                        new Document("$sum", 1)
                            .append(
                                "window",
                                new Document(
                                    "documents", List.of("unbounded", "current")))))));
    long after = skip == null ? 0 : skip;
    Document numbers = new Document("$gt", after);
    if (limit != null) {
      numbers.append("$lte", after + limit);
    }
    stages.add(new Document("$match", new Document(NUMBER, numbers)));
    stages.add(new Document("$sort", new Document(NUMBER, 1)));
    Document fields = projection(columns);
    if (fields != null) {
      stages.add(new Document("$project", fields));
    }
    return found(shown, columns, run(plan, stages));
  }

  /** The rows by their distance: this has to be the first stage. */
  private List<Document> around(Plan plan, Near near) {
    List<Document> after = stages(plan);
    Document match = new Document();
    if (!after.isEmpty() && after.get(0).get("$match") instanceof Document first) {
      match = first;
      after.remove(0);
    }
    Document stage =
        new Document(
                "near",
                new Document("type", "Point")
                    .append("coordinates", List.of(near.point().lng(), near.point().lat())))
            .append("distanceField", DISTANCE)
            .append("spherical", true)
            .append("key", near.column().name())
            .append("query", match);
    if (near.most() != null) {
      stage.append("maxDistance", near.most());
    }
    if (near.least() != null) {
      stage.append("minDistance", near.least());
    }
    after.add(0, new Document("$geoNear", stage));
    return after;
  }

  @Override
  long count(Condition where, Ranking near) {
    Plan plan = MongoFilter.plan(table, where);
    List<Document> stages = around(plan, (Near) near);
    stages.add(new Document("$count", "count"));
    List<Document> count = run(plan, stages);
    return count.isEmpty() ? 0 : ((Number) count.get(0).get("count")).longValue();
  }

  @Override
  Found near(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, Ranking near, long limit,
      Long skip) {
    List<AtColumn> columns = with(shown, keys);
    Plan plan = MongoFilter.plan(table, where);
    List<Document> stages = page(around(plan, (Near) near), columns, limit, skip);
    if (stages.get(stages.size() - 1).get("$project") instanceof Document fields) {
      fields.append(DISTANCE, 1);
    }
    List<Document> documents = run(plan, stages);
    Found found = found(shown, columns, documents);
    for (int i = 0; i < documents.size(); i++) {
      near.tell(found.rows().get(i), MongoValues.read(null, documents.get(i).get(DISTANCE)));
    }
    return found;
  }

  // ── Documents ─────────────────────────────────────────────────────────────

  /** The fields to read, or null for all. */
  private Document projection(List<AtColumn> columns) {
    Set<AtColumn> read = new HashSet<>(columns);
    if (table.columns().values().stream().allMatch(read::contains)) {
      return null;
    }
    Set<Field> whole = new HashSet<>();
    columns.forEach(
        column -> {
          List<Field> path = around.get(column);
          if (path != null) {
            whole.add(path.get(path.size() - 1));
          }
        });
    // (an object all of whose fields are read is read itself: it may be null)
    table
        .objects()
        .keySet()
        .forEach(
            path -> {
              if (table.below(path).stream()
                  .allMatch(one -> read.contains(one) || one.writeOnly() || one.sealed())) {
                whole.add(objects.get(path));
              }
            });
    Document out = new Document();
    for (AtColumn column : columns) {
      List<Field> path = around.get(column);
      if (path == null) {
        continue;
      }
      // (one inside of another that is read is no use)
      int first = 0;
      while (!whole.contains(path.get(first))) {
        first++;
      }
      String[] names = column.name().split("\\.");
      out.put(String.join(".", List.of(names).subList(0, first + 1)), 1);
    }
    if (!out.containsKey("_id")) {
      out.put("_id", out.isEmpty() ? 1 : 0);
    }
    return out;
  }

  private Found found(List<AtColumn> shown, List<AtColumn> columns, List<Document> documents) {
    List<Object[]> cells = new ArrayList<>(documents.size());
    for (Document document : documents) {
      Object[] of = new Object[columns.size()];
      for (int i = 0; i < of.length; i++) {
        of[i] = value(columns.get(i), MongoValues.at(document, columns.get(i).name()));
      }
      cells.add(of);
    }
    return new Found(
        table,
        columns,
        cells,
        rows(shown, documents),
        places -> rows(IntStream.of(places).mapToObj(columns::get).toList(), documents));
  }

  private List<Map<String, Object>> rows(List<AtColumn> shown, List<Document> documents) {
    Set<Field> wanted = new HashSet<>();
    Set<Field> whole = new HashSet<>();
    for (AtColumn column : shown) {
      List<Field> path = around.get(column);
      if (path != null) {
        wanted.addAll(path);
        whole.add(path.get(path.size() - 1));
      }
    }
    List<Map<String, Object>> out = new ArrayList<>(documents.size());
    documents.forEach(document -> out.add(row(root, document, wanted, whole)));
    return out;
  }

  private Object value(AtColumn column, Object stored) {
    return stored != null && column.encrypted()
        ? database.cipher().open(table.name(), column.path(), stored)
        : MongoValues.read(column, stored);
  }

  /** What there is of an object: a field without a value is left out, as it is stored. */
  private Map<String, Object> row(
      Field of, Document document, Set<Field> wanted, Set<Field> whole) {
    Map<String, Object> out = new LinkedHashMap<>();
    document.forEach(
        (name, stored) -> {
          Field field = of.fields.get(name);
          if (field == null) {
            // (JSON may hold what the model does not name)
            if (whole.contains(of)) {
              out.put(name, MongoValues.read(null, stored));
            }
          } else if (whole.contains(field)
              || wanted.contains(field) && !(field.column != null && field.column.encrypted())) {
            out.put(field.name, shown(field, stored, wanted, whole));
          }
        });
    return out;
  }

  private Object shown(Field field, Object stored, Set<Field> wanted, Set<Field> whole) {
    if (field.fields.isEmpty() || field.column != null && field.column.encrypted()) {
      return value(field.column, stored);
    }
    if (stored instanceof Document inside) {
      return row(field, inside, wanted, whole);
    }
    if (stored instanceof List<?> list) {
      List<Object> out = new ArrayList<>(list.size());
      list.forEach(one -> out.add(shown(field, one, wanted, whole)));
      return out;
    }
    return MongoValues.read(field.column, stored);
  }

  // ── To come ───────────────────────────────────────────────────────────────

  private static RequestException later(String what) {
    return RequestException.unavailable("", what + " are not available on MongoDB yet", "NOT_SUPPORTED");
  }

  @Override
  void checkZone(String zone) {}

  @Override
  List<Map<String, Object>> totals(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count) {
    throw later("Totals");
  }
}
