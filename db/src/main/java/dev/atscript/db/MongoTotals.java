package dev.atscript.db;

import dev.atscript.db.MongoOrder.By;
import dev.atscript.db.TotalsLevel.Bucket;
import dev.atscript.db.TotalsLevel.Computed;
import dev.atscript.db.TotalsLevel.Order;
import dev.atscript.query.Filters;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;

/** The stages of a {@link TotalsLevel}. */
final class MongoTotals {
  /** A field that is 1 for a group of documents, and 0 for the one there is without any. */
  private static final String MADE = "__atscript_made";
  /** Before the name of a sum: how many values it is of. */
  private static final String VALUES = "__as_n_";
  /** Before the number of a key without letter case: the text shown for the group. */
  private static final String SPELLING = "__as_v_k";

  /** The times a calendar is known for: from 1970-01-02 to the year 3000. */
  private static final double FIRST_TIME = 864e5;
  private static final double LAST_TIME = 3250368e7;
  private static final int DAY = 86_400_000;

  private final TotalsLevel level;
  private final MongoExpr conditions;

  /** @param fields what the conditions on single documents are about */
  MongoTotals(TotalsLevel level, MongoFilter.Fields fields) {
    this.level = level;
    this.conditions = new MongoExpr(fields);
  }

  /** One document for each group, in order. */
  List<Document> rows(List<Document> from) {
    List<Document> out = groups(from, true);
    out.addAll(MongoOrder.stages(by(level.sort)));
    if (level.skip != null && level.skip > 0) {
      out.add(new Document("$skip", level.skip));
    }
    if (level.limit != null) {
      out.add(new Document("$limit", level.limit));
    }
    return out;
  }

  /** The number of groups; null when there is one, whatever the documents. */
  List<Document> count(List<Document> from) {
    boolean conditional = level.having != null;
    if (level.groupBy.isEmpty() && !conditional && !level.computed.isEmpty()) {
      return null;
    }
    // (nothing computed either: every row counts)
    List<Document> out =
        level.groupBy.isEmpty() && level.computed.isEmpty() && !conditional
            ? new ArrayList<>(from)
            : groups(from, conditional);
    out.add(new Document("$count", "count"));
    return out;
  }

  private static List<By> by(List<Order> keys) {
    return keys.stream()
        .map(
            key ->
                new By(
                    key.column(),
                    key.descending(),
                    key.nulls() == null ? null : (Boolean) key.nulls().equals("first")))
        .toList();
  }

  /** @param computed whether anything but the number of groups is needed */
  private List<Document> groups(List<Document> from, boolean computed) {
    List<Document> out = new ArrayList<>(from);
    Document id = new Document();
    Document spellings = new Document();
    Document fields = new Document("_id", 0);
    for (int i = 0; i < level.groupBy.size(); i++) {
      String key = level.groupBy.get(i);
      Bucket bucket = level.buckets.get(key);
      AtColumn column = bucket == null ? level.source(key).column() : null;
      String name = bucket == null ? column.name() : name(key);
      if (bucket == null && ignoresCase(column)) {
        id.put("k" + i, SmallLetters.of("$" + name));
        // (the smallest: the same one for the same rows, in whatever order they are read)
        spellings.put(SPELLING + i, new Document("$min", MongoExpr.orNull("$" + name)));
        fields.put(name, "$" + SPELLING + i);
        continue;
      }
      id.put("k" + i, bucket == null ? MongoExpr.orNull("$" + name) : bucket(bucket));
      fields.put(name, "$_id.k" + i);
    }
    Document group = new Document("_id", id);
    if (!computed) {
      out.add(new Document("$group", group));
      return out;
    }
    group.putAll(spellings);
    if (!level.picks.isEmpty()) {
      out.addAll(MongoOrder.stages(by(level.rowOrder)));
    }
    Document none = new Document(MADE, 0);
    for (Computed one : level.functions) {
      List<Object> of = one.of().stream().map(column -> operand(one, column)).toList();
      function(one, of.size() == 1 ? of.get(0) : of, group, fields);
      none.put(name(one.alias()), one.fn().startsWith("count") ? 0 : null);
    }
    for (Computed one : level.overExpressions) {
      Object value =
          MongoExpr.arithmetic(one.expr(), name -> level.source(name).column().name());
      function(one, value, group, fields);
      none.put(name(one.alias()), null);
    }
    for (Computed one : level.picks) {
      String of = "$" + one.of().get(0).name();
      group.put(name(one.alias()), new Document("$" + one.fn(), MongoExpr.orNull(of)));
      fields.put(name(one.alias()), 1);
      none.put(name(one.alias()), null);
    }
    out.add(new Document("$group", group));
    boolean single = level.groupBy.isEmpty() && !level.computed.isEmpty();
    if (single) {
      fields.put(MADE, new Document("$literal", 1));
    }
    out.add(new Document("$project", fields));
    if (single) {
      // (without groups there is one row, also of no documents)
      out.add(
          new Document(
              "$unionWith",
              new Document("pipeline", List.of(new Document("$documents", List.of(none))))));
      out.add(new Document("$sort", new Document(MADE, -1)));
      out.add(new Document("$limit", 1));
    }
    for (Computed one : level.expressions) {
      Object value =
          MongoExpr.arithmetic(one.expr(), name -> level.result(name).column().name());
      out.add(new Document("$addFields", new Document(name(one.alias()), value)));
    }
    if (level.having != null) {
      Document having = MongoFilter.having(level.having, name -> level.result(name).column());
      if (!having.isEmpty()) {
        out.add(new Document("$match", having));
      }
    }
    return out;
  }

  /** Whether texts that differ in letter case only are one value, as they are to a filter. */
  private static boolean ignoresCase(AtColumn column) {
    return column.collate().equals("nocase");
  }

  private String name(String alias) {
    return level.computed.get(alias).column().name();
  }

  /** What a function reads of a document: an exact sum needs decimals. */
  private static Object operand(Computed one, AtColumn column) {
    String of = "$" + column.name();
    if (one.fn().equals("countDistinct") && ignoresCase(column)) {
      return SmallLetters.of(of);
    }
    boolean adds = one.fn().equals("sum") || one.fn().equals("avg");
    String design = column.design();
    return adds && (design.equals("decimal") || design.equals("long"))
        ? MongoExpr.converted(of, "decimal")
        : of;
  }

  /** @param of a field, an expression, or a list of fields, which may be empty */
  private void function(Computed one, Object of, Document group, Document fields) {
    String alias = name(one.alias());
    Document where =
        one.where() == null ? null : Filters.walkFilter(one.where(), conditions);
    Object value = where == null ? of : MongoExpr.when(where, of, null);
    fields.put(alias, 1);
    switch (one.fn()) {
      case "count" -> group.put(alias, count(of, where));
      case "countDistinct" -> {
        group.put(alias, new Document("$addToSet", distinct(of, value, where)));
        fields.put(alias, new Document("$size", "$" + alias));
      }
      case "sum" -> {
        group.put(alias, new Document("$sum", value));
        group.put(VALUES + alias, count(of, where));
        fields.put(
            alias,
            MongoExpr.when(MongoExpr.of("$eq", "$" + VALUES + alias, 0), null, "$" + alias));
      }
      default -> group.put(alias, new Document("$" + one.fn(), value));
    }
  }

  private static Object distinct(Object of, Object value, Document where) {
    if (!(of instanceof List<?> several)) {
      return MongoExpr.of("$ifNull", value, "$$REMOVE");
    }
    List<Document> all = new ArrayList<>();
    several.forEach(one -> all.add(MongoExpr.notNull(one)));
    if (where != null) {
      all.add(where);
    }
    return MongoExpr.when(new Document("$and", all), of, "$$REMOVE");
  }

  private static Document count(Object of, Document where) {
    boolean rows = of instanceof List;
    if (rows && where == null) {
      return new Document("$sum", 1);
    }
    Document counted =
        rows
            ? where
            : where == null
                ? MongoExpr.notNull(of)
                : MongoExpr.of("$and", where, MongoExpr.notNull(of));
    return new Document("$sum", MongoExpr.when(counted, 1, 0));
  }

  // ── Calendar ──────────────────────────────────────────────────────────────

  /**
   * The first day of the day, week, … of a time, as it is called in the zone. No time of a clock is
   * made back into one of the world: a day may lack its midnight.
   */
  private static Document bucket(Bucket bucket) {
    String name = "$" + bucket.of().name();
    // (a date is never between two numbers)
    Object of = bucket.of().series() ? new Document("$toLong", name) : name;
    Document date = new Document("$toDate", new Document("$toLong", of));
    String format =
        switch (bucket.unit()) {
          case "hour" -> "%Y-%m-%dT%H:00";
          case "day" -> "%Y-%m-%d";
          case "month" -> "%Y-%m-01";
          case "year" -> "%Y-01-01";
          default -> null;
        };
    Document label =
        format != null
            ? text(date, format).append("timezone", bucket.zone())
            : text(firstDay(bucket), "%Y-%m-%d");
    Document made = new Document("$dateToString", label);
    if (format == null) {
      Document parts =
          new Document(
              "$dateToParts", new Document("date", date).append("timezone", bucket.zone()));
      made = let("p", parts, made);
    }
    return MongoExpr.when(
        MongoExpr.of(
            "$and", MongoExpr.of("$gte", of, FIRST_TIME), MongoExpr.of("$lt", of, LAST_TIME)),
        made,
        null);
  }

  private static Document text(Object date, String format) {
    return new Document("date", date).append("format", format);
  }

  private static Document let(String name, Object value, Object in) {
    return new Document("$let", new Document("vars", new Document(name, value)).append("in", in));
  }

  private static Document firstDay(Bucket bucket) {
    Document day = new Document("year", "$$p.year");
    if (bucket.unit().equals("quarter")) {
      Document into =
          MongoExpr.of("$mod", MongoExpr.of("$subtract", "$$p.month", 1), 3);
      day.append("month", MongoExpr.of("$subtract", "$$p.month", into)).append("day", 1);
      return new Document("$dateFromParts", day);
    }
    day.append("month", "$$p.month").append("day", "$$p.day");
    Document after =
        MongoExpr.of("$subtract", new Document("$isoDayOfWeek", "$$n"), bucket.weekStart());
    Document back = MongoExpr.of("$mod", MongoExpr.of("$add", after, 7), 7);
    return let(
        "n",
        new Document("$dateFromParts", day),
        MongoExpr.of("$subtract", "$$n", MongoExpr.of("$multiply", back, DAY)));
  }

  // ── Answers ───────────────────────────────────────────────────────────────

  List<Map<String, Object>> read(List<Document> documents) {
    List<AtColumn> columns = level.columns();
    List<Map<String, Object>> out = new ArrayList<>(documents.size());
    for (Document document : documents) {
      Map<String, Object> row = new LinkedHashMap<>();
      for (AtColumn column : columns) {
        Map<String, Object> at = row;
        String path = column.path();
        // (the name of a total is no path)
        boolean field = column.type() != null;
        for (int dot = path.indexOf('.'); field && dot > 0; dot = path.indexOf('.')) {
          at =
              Values.object(
                  at.computeIfAbsent(
                      path.substring(0, dot), one -> new LinkedHashMap<String, Object>()));
          path = path.substring(dot + 1);
        }
        at.put(path, MongoValues.read(column, MongoValues.at(document, column.name())));
      }
      out.add(row);
    }
    return out;
  }
}
