package dev.atscript.db;

import com.mongodb.client.AggregateIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Collation;
import com.mongodb.client.model.CollationStrength;
import com.mongodb.client.model.CountOptions;
import dev.atscript.db.GeoSearch.Near;
import dev.atscript.db.MongoFilter.Plan;
import dev.atscript.db.MongoFilter.Where;
import dev.atscript.db.MongoOrder.By;
import dev.atscript.db.MongoSearchIndex.MongoMatch;
import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Excerpt;
import dev.atscript.db.TextSearch.Search;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;
import org.bson.Document;

/** Reads the documents of one collection. */
final class MongoRows extends RowSource {
  private static final String NUMBER = "__atscript_rn";
  private static final String DISTANCE = "__atscript_distance";
  private static final String SCORE = MongoSearchIndex.SCORE;
  private static final String MARKED = "__atscript_marked";
  private static final String TEXT = "__atscript_text";

  /** How many rows {@code $vectorSearch} looks at, at most. */
  private static final int MOST_NEAR = 10_000;

  /** A field of the documents, with those inside of it by the names they are stored by. */
  private static final class Field {
    final String name;
    final AtColumn column;
    final Map<String, Field> fields = new LinkedHashMap<>();

    /**
     * An object that may be missing, with a field in it that is never read: left out where nothing else is
     * in it, or it would tell that this field has a value.
     */
    boolean hides;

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
      if (column.derived()) {
        // (another name for a field of the document: see row())
        continue;
      }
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
    for (String path : table.objects().keySet()) {
      Field object = known.get(path);
      if (object != null
          && missing(path)
          && table.below(path).stream().anyMatch(one -> one.writeOnly() || one.sealed())) {
        object.hides = true;
      }
    }
  }

  /** Whether a row may be without an object, or without one around it. */
  private boolean missing(String path) {
    for (int dot = path.length(); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      if (table.objects().getOrDefault(path.substring(0, dot), AtTable.Empty.REQUIRED)
          != AtTable.Empty.REQUIRED) {
        return true;
      }
    }
    return false;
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
        : ((MongoMatch) search.match()).condition().and(where);
  }

  @Override
  Condition matching(List<AtColumn> columns, List<List<Object>> keys) {
    if (columns.size() == 1) {
      List<Object> values = new ArrayList<>(keys.size());
      keys.forEach(key -> values.add(stored(columns.get(0), key.get(0))));
      return MongoFilter.made(way -> MongoFilter.exactly(columns.get(0), values, way));
    }
    return MongoFilter.made(way -> any(columns, keys, way));
  }

  private Document any(List<AtColumn> columns, List<List<Object>> keys, String way) {
    List<Document> rows = new ArrayList<>(keys.size());
    for (List<Object> key : keys) {
      Document row = new Document();
      List<Document> texts = new ArrayList<>();
      for (int i = 0; i < key.size(); i++) {
        AtColumn column = columns.get(i);
        Object value = stored(column, key.get(i));
        if (way.equals(MongoFilter.BINARY) || !(value instanceof String)) {
          row.put(column.name(), value);
        } else {
          texts.add(MongoFilter.exactly(column, List.of(value), way));
        }
      }
      rows.add(texts.isEmpty() ? row : row.append("$and", texts));
    }
    return new Document("$or", rows);
  }

  private Object stored(AtColumn column, Object value) {
    return MongoValues.compared(column, value);
  }

  // ── Orders ────────────────────────────────────────────────────────────────

  private static List<By> by(List<Key> keys) {
    return keys.stream()
        .map(key -> new By(key.column().name(), key.descending(), key.nullsFirst()))
        .toList();
  }

  // ── Rows ──────────────────────────────────────────────────────────────────

  private MongoCollection<Document> documents() {
    return database.collection(table, false);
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
          Document count = pipeline(stages).collation(collation(plan)).first();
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
    List<By> by = by(order);
    Document fields = projection(columns);
    if (plan.stages() == null && MongoOrder.flags(by) == null) {
      return found(
          shown,
          columns,
          database.ask(
              () -> {
                FindIterable<Document> rows =
                    database.session() == null
                        ? documents().find(plan.match())
                        : documents().find(database.session(), plan.match());
                rows.collation(collation(plan)).projection(fields).sort(MongoOrder.sort(by));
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
    stages.addAll(MongoOrder.stages(by));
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
    Excerpt excerpt = page.excerpt();
    if (!page.best() && excerpt == null) {
      return find(shown, keys, where, page.order(), limit, skip);
    }
    List<AtColumn> columns = with(shown, keys);
    Plan plan = MongoFilter.plan(table, where);
    List<Document> stages = stages(plan);
    stages.addAll(
        page.best()
            ? ((MongoMatch) page.search().match()).order()
            : MongoOrder.stages(by(page.order())));
    if (excerpt == null) {
      return found(shown, columns, run(plan, page(stages, columns, limit, skip)));
    }
    stages.set(0, AtlasSearchIndex.marking(stages.get(0), excerpt.column()));
    Document more =
        new Document(MARKED, new Document("$meta", "searchHighlights"))
            .append(TEXT, "$" + excerpt.column().name());
    List<Document> documents = run(plan, page(stages, columns, limit, skip, more));
    Found found = found(shown, columns, documents);
    for (int i = 0; i < documents.size(); i++) {
      Document document = documents.get(i);
      found
          .rows()
          .get(i)
          .put(
              "$snippet",
              AtlasSearchIndex.excerpt(document.get(MARKED), document.get(TEXT), excerpt.size()));
    }
    return found;
  }

  private List<Document> page(
      List<Document> stages, List<AtColumn> columns, Long limit, Long skip) {
    return page(stages, columns, limit, skip, null);
  }

  /** {@code more} is computed for the rows of the page only; may be null. */
  private List<Document> page(
      List<Document> stages, List<AtColumn> columns, Long limit, Long skip, Document more) {
    if (skip != null && skip > 0) {
      stages.add(new Document("$skip", skip));
    }
    if (limit != null) {
      stages.add(new Document("$limit", limit));
    }
    Document fields = projection(columns);
    if (more != null) {
      stages.add(new Document("$addFields", more));
    }
    if (fields != null) {
      if (more != null) {
        more.keySet().forEach(name -> fields.append(name, 1));
      }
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
    Document flags = MongoOrder.flags(by(order));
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
                .append("sortBy", sorted(order))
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
    // (texts that are the same to the question may be those of different groups)
    boolean mixed =
        plan.collation() != null && by.stream().anyMatch(one -> one.design().equals("string"));
    if (mixed) {
      stages.set(stages.size() - 1, new Document("$sort", sorted(order)));
      return found(shown, columns, ofEach(by, run(plan, page(stages, columns, null, null)), after, limit));
    }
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

  private static Document sorted(List<Key> order) {
    return order.isEmpty() ? new Document("_id", 1) : MongoOrder.sort(by(order));
  }

  /** The documents of each group from the one after {@code after} on. */
  private static List<Document> ofEach(
      List<AtColumn> by, List<Document> documents, long after, Long limit) {
    Map<List<Object>, Long> seen = new HashMap<>();
    List<Document> out = new ArrayList<>();
    for (Document document : documents) {
      List<Object> key = new ArrayList<>();
      by.forEach(column -> key.add(MongoValues.at(document, column.name())));
      long number = seen.merge(key, 1L, Long::sum);
      if (number > after && (limit == null || number <= after + limit)) {
        out.add(document);
      }
    }
    return out;
  }

  /** The rows nearest in meaning, with their scores. */
  private Plan nearest(Condition where, VectorSearch.Near near, long reach) {
    if (reach > MOST_NEAR) {
      throw RequestException.invalidQuery(
          "$limit", "Vector search on MongoDB reaches the nearest " + MOST_NEAR + " rows only");
    }
    List<Double> vector = new ArrayList<>(near.vector().length);
    for (double n : near.vector()) {
      vector.add(n);
    }
    Document search =
        new Document("index", near.index().key())
            .append("path", near.index().column().name())
            .append("queryVector", vector)
            .append("numCandidates", Math.min(Math.max(reach * 10, 100), MOST_NEAR))
            .append("limit", reach);
    Document before = MongoFilter.before(table, where, near.index().filters());
    if (before != null) {
      search.append("filter", before);
    }
    Plan plan =
        MongoFilter.plan(
            table, new Where(new Document("$vectorSearch", search), List.of()).and(where));
    List<Document> stages = stages(plan);
    stages.add(
        1,
        new Document(
            "$addFields",
            new Document(SCORE, new Document("$meta", "vectorSearchScore"))));
    if (near.least() != null) {
      stages.add(
          2, new Document("$match", new Document(SCORE, new Document("$gte", near.least()))));
    }
    return new Plan(null, stages, plan.collation());
  }

  /** The nearest rows of {@code where}. */
  private Plan around(Condition where, Ranking near, long reach) {
    if (near instanceof VectorSearch.Near meaning) {
      return nearest(where, meaning, reach);
    }
    Plan plan = MongoFilter.plan(table, where);
    return new Plan(null, around(plan, (Near) near), plan.collation());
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
  long count(Condition where, Ranking near, long reach) {
    Plan plan = around(where, near, reach);
    List<Document> stages = stages(plan);
    stages.add(new Document("$count", "count"));
    List<Document> count = run(plan, stages);
    return count.isEmpty() ? 0 : ((Number) count.get(0).get("count")).longValue();
  }

  @Override
  Found near(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, Ranking near, List<Key> order,
      long limit, Long skip) {
    List<AtColumn> columns = with(shown, keys);
    VectorSearch.Near meaning = near instanceof VectorSearch.Near one ? one : null;
    long reach = (skip == null ? 0 : skip) + limit;
    Plan plan = around(where, near, reach);
    List<Document> stages = stages(plan);
    stages.addAll(MongoOrder.stages(by(order)));
    page(stages, columns, limit, skip);
    if (stages.get(stages.size() - 1).get("$project") instanceof Document fields) {
      fields.append(meaning == null ? DISTANCE : SCORE, 1);
    }
    List<Document> documents = run(plan, stages);
    Found found = found(shown, columns, documents);
    for (int i = 0; i < documents.size(); i++) {
      Map<String, Object> row = found.rows().get(i);
      if (meaning == null) {
        near.tell(row, MongoValues.read(null, documents.get(i).get(DISTANCE)));
      } else {
        meaning.score(row, ((Number) documents.get(i).get(SCORE)).doubleValue());
      }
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
    for (AtColumn column : columns) {
      if (column.derived() && !covered(column.name(), out)) {
        out.put(column.name(), 1);
      }
    }
    if (!out.containsKey("_id")) {
      out.put("_id", out.isEmpty() ? 1 : 0);
    }
    return out;
  }

  /** Whether a field is read with an object it is in. */
  private static boolean covered(String name, Document read) {
    for (int dot = name.indexOf('.'); dot > 0; dot = name.indexOf('.', dot + 1)) {
      if (read.containsKey(name.substring(0, dot))) {
        return true;
      }
    }
    return false;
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
    List<AtColumn> derived = shown.stream().filter(AtColumn::derived).toList();
    for (Document document : documents) {
      Map<String, Object> row = row(root, document, wanted, whole);
      for (AtColumn column : derived) {
        // (it is null where there is none, as in a column)
        row.put(column.path(), value(column, MongoValues.at(document, column.name())));
      }
      out.add(row);
    }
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
            Object shown = shown(field, stored, wanted, whole);
            if (!field.hides || !(shown instanceof Map<?, ?> object && object.isEmpty())) {
              out.put(field.name, shown);
            }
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

  // ── Totals ────────────────────────────────────────────────────────────────

  /** (the database says itself which one it does not know) */
  @Override
  void checkZone(String zone) {}

  /** Texts are compared as they are: a way to compare them would be that of the groups too. */
  @Override
  List<Map<String, Object>> totals(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count) {
    MongoTotals totals = new MongoTotals(level, MongoFilter.Fields.of(table));
    List<Document> stages = stages(MongoFilter.plan(table, where, true));
    if (outer != null) {
      stages = totals.rows(stages);
      totals = new MongoTotals(outer, name -> level.result(name).column());
    }
    if (count) {
      List<Document> groups = totals.count(stages);
      List<Document> found = groups == null ? null : aggregate(groups);
      Object number =
          found == null ? 1 : found.isEmpty() ? 0 : found.get(0).get("count");
      return List.of(Map.of("count", ((Number) number).longValue()));
    }
    Long limit = (outer == null ? level : outer).limit;
    return limit != null && limit == 0
        ? List.of()
        : totals.read(aggregate(totals.rows(stages)));
  }

  private List<Document> aggregate(List<Document> stages) {
    return database.ask(() -> pipeline(stages).into(new ArrayList<>()));
  }
}
