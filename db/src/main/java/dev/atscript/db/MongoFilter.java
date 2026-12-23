package dev.atscript.db;

import dev.atscript.Normalizer;
import dev.atscript.db.AtTable.Relation;
import dev.atscript.db.AtTable.Via;
import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import dev.atscript.query.RegExpValue;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.ObjectId;

/** Makes the conditions of requests into what MongoDB is asked. */
final class MongoFilter {
  /**
   * Some rows of a table: those that meet all of these parts.
   *
   * @param first the stage that finds them, where one has to come before all others, or null
   */
  record Where(Document first, List<Part> parts) implements Condition {
    @Override
    public Condition and(Condition other) {
      if (other == Condition.ALL) {
        return this;
      }
      List<Part> all = new ArrayList<>(parts);
      all.addAll(((Where) other).parts);
      return new Where(first == null ? ((Where) other).first : first, all);
    }
  }

  /** The filter of a client with its rules, or a condition that is made already. */
  record Part(Map<String, Object> filter, ReadRules rules, Document made) {}

  /**
   * How to find the rows.
   *
   * @param stages null when {@code match} is all there is to it
   * @param collation how texts are compared, or null
   */
  record Plan(Document match, List<Document> stages, Document collation) {}

  /** What a filter names. */
  interface Fields {
    /** A field, or null for an object. */
    AtColumn column(String path);

    /** The fields of an object. */
    default List<AtColumn> below(String path) {
      return List.of();
    }

    static Fields of(AtTable table) {
      return new Fields() {
        @Override
        public AtColumn column(String path) {
          return table.columns().get(path);
        }

        @Override
        public List<AtColumn> below(String path) {
          return table.below(path);
        }
      };
    }
  }

  /** A regular expression. */
  record Pattern(String source, String flags) {}

  private static final String TEMP = "__atscript_rf_";
  private static final Document NO_ROWS = new Document("_id", new Document("$in", List.of()));

  /** (as MongoDB has it) */
  private static final double EARTH_RADIUS = 6_378_100;

  private static final java.util.regex.Pattern REGEX =
      java.util.regex.Pattern.compile("(?s)/(.+)/([gimsuy]*)");
  private static final java.util.regex.Pattern SPECIAL =
      java.util.regex.Pattern.compile("[\\\\^$.|?*+()\\[\\]{}]");
  private static final Set<String> COMPARISONS =
      Set.of("$eq", "$ne", "$gt", "$gte", "$lt", "$lte", "$in", "$nin");
  private static final Set<String> RANGES = Set.of("$gt", "$gte", "$lt", "$lte");

  /** Numbers the look-ups of a request. */
  private int next;

  private MongoFilter() {}

  static Where where(Map<String, Object> filter, ReadRules rules) {
    return new Where(
        null,
        filter == null || filter.isEmpty() ? List.of() : List.of(new Part(filter, rules, null)));
  }

  static Where made(Document condition) {
    return new Where(null, List.of(new Part(null, null, condition)));
  }

  /** A condition on groups. */
  static Document having(Map<String, Object> filter, Fields fields) {
    return Filters.walkFilter(filter, new MongoFilter().new Visitor(fields));
  }

  /** The pattern a text is: {@code /source/flags}, or the source alone. */
  static Pattern pattern(Object value) {
    Matcher parts = REGEX.matcher(String.valueOf(value));
    return parts.matches()
        ? new Pattern(parts.group(1), parts.group(2))
        : new Pattern(String.valueOf(value), "");
  }

  /** What to compare a field with. */
  static Object operand(AtColumn column, String op, Object value) {
    if (value instanceof List<?> list && (op.equals("$in") || op.equals("$nin"))) {
      List<Object> out = new ArrayList<>();
      list.forEach(one -> out.add(one(column, one, true)));
      return out;
    }
    return one(column, value, op.equals("$eq") || op.equals("$ne"));
  }

  /** (values are stored normalized: only a range is of the ones asked) */
  private static Object one(AtColumn column, Object value, boolean equal) {
    Object asked =
        equal && column.type() != null ? Normalizer.normalize(column.type(), value) : value;
    return MongoValues.compared(column, asked);
  }

  static Plan plan(AtTable table, Condition where) {
    List<Part> parts = parts(where);
    Document first = where instanceof Where some ? some.first : null;
    MongoFilter filter = new MongoFilter();
    if (parts.stream().noneMatch(part -> relational(part.filter))) {
      Set<String> texts = new LinkedHashSet<>();
      List<Document> all = new ArrayList<>();
      for (Part part : parts) {
        all.add(
            part.made != null
                ? part.made
                : Filters.walkFilter(part.filter, filter.new Visitor(table, part.rules, texts)));
      }
      Document match = and(all);
      return first == null
          ? new Plan(match, null, collation(texts))
          : new Plan(
              null,
              match.isEmpty() ? List.of(first) : List.of(first, new Document("$match", match)),
              collation(texts));
    }
    // (one collation would be that of the related tables too: here each comparison has its own)
    List<Document> stages = filter.stages(table, parts, true);
    if (first != null) {
      stages.add(0, first);
    }
    return new Plan(null, stages, null);
  }

  private static List<Part> parts(Condition where) {
    return where == Condition.ALL ? List.of() : ((Where) where).parts;
  }

  /**
   * What {@code $vectorSearch} can tell of a condition by itself, so that it looks for the nearest
   * among the rows that meet it: comparisons of {@code fields} with plain values. Null for nothing.
   */
  static Document before(AtTable table, Condition where, List<AtColumn> fields) {
    List<Document> out = new ArrayList<>();
    for (Part part : parts(where)) {
      for (Map<String, Object> one : conjuncts(part.filter, new ArrayList<>())) {
        one.forEach(
            (path, asked) -> {
              AtColumn column = table.columns().get(path);
              // (it compares texts as they are)
              if (column != null && fields.contains(column) && way(column) == null) {
                Document compared = compared(column, asked);
                if (compared != null) {
                  out.add(new Document(column.name(), compared));
                }
              }
            });
      }
    }
    return out.isEmpty() ? null : and(out);
  }

  private static Document compared(AtColumn column, Object asked) {
    Map<String, Object> ops =
        asked instanceof Map<?, ?> ? Values.object(asked) : Map.of("$eq", asked == null ? "" : asked);
    Document out = new Document();
    for (Map.Entry<String, Object> op : ops.entrySet()) {
      Object value = COMPARISONS.contains(op.getKey()) ? op.getValue() : null;
      if (asked == null || value == null || value instanceof List<?> list && list.contains(null)) {
        return null;
      }
      Object stored = operand(column, op.getKey(), value);
      List<?> all = stored instanceof List<?> list ? list : List.of(stored);
      if (all.isEmpty() || !all.stream().allMatch(MongoFilter::plain)) {
        return null;
      }
      out.append(op.getKey(), stored);
    }
    return out.isEmpty() ? null : out;
  }

  private static boolean plain(Object value) {
    return value instanceof String
        || value instanceof Boolean
        || value instanceof Integer
        || value instanceof Long
        || value instanceof Double n && Double.isFinite(n)
        || value instanceof Date
        || value instanceof ObjectId;
  }

  /** How the texts of a field are compared, or null for as they are. */
  private static String way(AtColumn column) {
    Object collate = column.type() == null ? null : column.type().meta("db.column.collate");
    return collate == null || collate.equals("binary") ? null : collate.toString();
  }

  private static Document collation(Set<String> texts) {
    int strength = texts.contains("unicode") ? 1 : texts.contains("nocase") ? 2 : 0;
    return strength == 0 ? null : new Document("locale", "en").append("strength", strength);
  }

  /** Whether a filter asks for related rows. */
  private static boolean relational(Object filter) {
    if (filter instanceof Map<?, ?> map) {
      return map.containsKey("$some") || map.containsKey("$none")
          || map.values().stream().anyMatch(MongoFilter::relational);
    }
    return filter instanceof List<?> list && list.stream().anyMatch(MongoFilter::relational);
  }

  /** What can be told without other tables comes first: fewer rows are looked up then. */
  private List<Document> stages(AtTable table, List<Part> parts, boolean unset) {
    List<Document> before = new ArrayList<>();
    List<Document> after = new ArrayList<>();
    List<Document> lookups = new ArrayList<>();
    List<String> temp = new ArrayList<>();
    for (Part part : parts) {
      if (part.made != null) {
        before.add(part.made);
        continue;
      }
      Visitor visitor = new Visitor(table, part.rules, null);
      visitor.lookups = lookups;
      visitor.temp = temp;
      for (Map<String, Object> one : conjuncts(part.filter, new ArrayList<>())) {
        (relational(one) ? after : before).add(Filters.walkFilter(one, visitor));
      }
    }
    List<Document> out = new ArrayList<>();
    if (!and(before).isEmpty()) {
      out.add(new Document("$match", and(before)));
    }
    out.addAll(lookups);
    if (!and(after).isEmpty()) {
      out.add(new Document("$match", and(after)));
    }
    if (unset && !temp.isEmpty()) {
      out.add(new Document("$unset", temp));
    }
    return out;
  }

  private static List<Map<String, Object>> conjuncts(
      Map<String, Object> filter, List<Map<String, Object>> out) {
    if (filter == null) {
      return out;
    }
    filter.forEach(
        (key, value) -> {
          if (key.equals("$and") && value instanceof List<?> all) {
            all.forEach(one -> conjuncts(Values.object(one), out));
          } else {
            Map<String, Object> one = new java.util.LinkedHashMap<>();
            one.put(key, value);
            out.add(one);
          }
        });
    return out;
  }

  private static Document and(List<Document> parts) {
    List<Document> all = parts.stream().filter(part -> !part.isEmpty()).toList();
    return all.isEmpty()
        ? new Document()
        : all.size() == 1 ? all.get(0) : new Document("$and", all);
  }

  /**
   * The rows of another table whose fields hold the values of this one. Nothing holds a missing
   * value; the first stage is bare, so that an index serves it.
   */
  private static Document lookup(
      AtTable from, String as, String prefix, List<AtColumn> outer, List<AtColumn> inner,
      List<Document> then) {
    Document let = new Document();
    List<Document> equal = new ArrayList<>();
    Document there = new Document();
    for (int i = 0; i < outer.size(); i++) {
      String name = prefix + "k" + i;
      List<Object> or = new ArrayList<>();
      or.add("$" + outer.get(i).name());
      or.add(null);
      let.put(name, new Document("$ifNull", or));
      equal.add(new Document("$eq", List.of("$" + inner.get(i).name(), "$$" + name)));
      there.put(inner.get(i).name(), new Document("$ne", null));
    }
    List<Document> pipeline = new ArrayList<>();
    pipeline.add(
        new Document(
            "$match",
            new Document(
                "$expr", equal.size() == 1 ? equal.get(0) : new Document("$and", equal))));
    pipeline.add(new Document("$match", there));
    pipeline.addAll(then);
    return new Document(
        "$lookup",
        new Document("from", from.name())
            .append("let", let)
            .append("pipeline", pipeline)
            .append("as", as));
  }

  private final class Visitor implements FilterVisitor<Document> {
    private final Fields names;

    /** (null for groups: nothing is related to those) */
    private final AtTable table;

    private final ReadRules rules;

    /** Takes the ways the texts of the fields are compared; null to write each comparison so. */
    private final Set<String> texts;

    private List<Document> lookups;
    private List<String> temp;

    Visitor(Fields names) {
      this.names = names;
      this.table = null;
      this.rules = ReadRules.ALL;
      this.texts = new LinkedHashSet<>();
    }

    Visitor(AtTable table, ReadRules rules, Set<String> texts) {
      this.names = Fields.of(table);
      this.table = table;
      this.rules = rules;
      this.texts = texts;
    }

    @Override
    public Document comparison(String path, String op, Object value) {
      AtColumn column = names.column(path);
      if (column == null) {
        return ofObject(path, op, value);
      }
      String field = column.name();
      Object collate =
          column.type() == null ? null : column.type().meta("db.column.collate");
      if (collate != null && texts != null) {
        texts.add(collate.toString());
      }
      if (value instanceof RegExpValue regex) {
        Object pattern =
            column.kinds().integerText()
                ? null
                : new BsonRegularExpression(regex.source(), options(regex.flags()));
        if (pattern == null) {
          Document digits = new Document("$expr", MongoExpr.digits("$" + field, regex.source(), regex.flags()));
          return op.equals("$ne") ? not(digits) : digits;
        }
        return new Document(field, op.equals("$ne") ? new Document("$not", pattern) : pattern);
      }
      switch (op) {
        case "$exists" -> {
          return new Document(field, (Boolean) value ? new Document("$ne", null) : null);
        }
        case "$regex" -> {
          Pattern pattern = pattern(value);
          String source = pattern.source();
          String flags = pattern.flags();
          if (column.kinds().integerText()) {
            return new Document("$expr", MongoExpr.digits("$" + field, source, flags));
          }
          Document regex = new Document("$regex", source);
          return new Document(field, flags.isEmpty() ? regex : regex.append("$options", flags));
        }
        case "$geoWithin" -> {
          Map<String, Object> circle = Values.object(value);
          double radius = ((Number) circle.get("radius")).doubleValue() / EARTH_RADIUS;
          return new Document(
              field,
              new Document(
                  "$geoWithin",
                  new Document(
                      "$centerSphere",
                      List.of(MongoValues.plain(circle.get("center")), radius))));
        }
        default -> {}
      }
      if (RANGES.contains(op) && value == null) {
        return NO_ROWS;
      }
      Object stored = operand(column, op, value);
      if (collate != null && texts == null) {
        Document own = collated(field, op, stored, collate.toString());
        if (own != null) {
          return own;
        }
      }
      return new Document(field, op.equals("$eq") ? stored : new Document(op, stored));
    }

    /** An object is null when all of its fields are. */
    private Document ofObject(String path, String op, Object value) {
      boolean present = op.equals("$ne") || op.equals("$exists") && (Boolean) value;
      List<Document> fields =
          names.below(path).stream()
              .map(leaf -> new Document(leaf.name(), present ? new Document("$ne", null) : null))
              .toList();
      return present ? or(fields) : and(fields);
    }

    /** A comparison of texts where the request has no way of its own to compare them. */
    private Document collated(String field, String op, Object value, String way) {
      boolean text =
          value instanceof String
              || value instanceof List<?> list && list.stream().anyMatch(String.class::isInstance);
      if (!text || way.equals("binary") || op.equals("$size")) {
        return null;
      }
      if (way.equals("nocase")) {
        switch (op) {
          case "$eq" -> {
            return new Document(field, exact(value));
          }
          case "$ne" -> {
            return new Document(field, new Document("$not", exact(value)));
          }
          case "$in", "$nin" -> {
            return new Document(
                field, new Document(op, ((List<?>) value).stream().map(this::exact).toList()));
          }
          default -> {}
        }
      }
      String problem =
          "\"" + op + "\" on the " + way + " field \"" + field + "\" cannot be combined with"
              + " relational predicates on MongoDB (a pipeline with $lookup stages cannot apply a"
              + " per-field collation) — only $eq / $ne / $in / $nin / $regex / $exists on a"
              + " 'nocase' field are supported there";
      throw RequestException.of(
          400,
          "Bad Request",
          problem,
          "REL_FILTER_NOT_SUPPORTED",
          List.of(RequestException.entry(field, problem, null, null)));
    }

    private Object exact(Object value) {
      return value instanceof String text
          ? new BsonRegularExpression(
              "^" + SPECIAL.matcher(text).replaceAll("\\\\$0").replace("\0", "\\x00") + "\\z", "i")
          : value;
    }

    /** (as the JavaScript driver writes them) */
    private static String options(String flags) {
      return (flags.contains("i") ? "i" : "") + (flags.contains("m") ? "m" : "")
          + (flags.contains("s") ? "s" : "");
    }

    @Override
    public Document and(List<Document> parts) {
      return parts.isEmpty()
          ? new Document()
          : parts.size() == 1 ? parts.get(0) : new Document("$and", parts);
    }

    @Override
    public Document or(List<Document> parts) {
      return parts.isEmpty()
          ? NO_ROWS
          : parts.size() == 1 ? parts.get(0) : new Document("$or", parts);
    }

    @Override
    public Document not(Document part) {
      return new Document("$nor", List.of(part));
    }

    /** Looks one related row up, into a field of its own. */
    @Override
    public Document relation(String path, String op, Map<String, Object> operand) {
      Relation relation = table.relationNamed(path);
      AtTable target = table.related(relation);
      ReadRules inside = rules.related(path);
      int number = next++;
      String as = TEMP + number;
      List<Document> one =
          List.of(new Document("$limit", 1), new Document("$project", new Document("_id", 1)));
      List<Part> related = new ArrayList<>();
      related.add(new Part(relation.filter(), ReadRules.ALL, null));
      related.add(new Part(operand, inside, null));
      related.add(new Part(target.gate().scope(inside), ReadRules.ALL, null));
      Via via = relation.via();
      List<AtColumn> here = table.columns(relation.local());
      List<AtColumn> there = target.columns(relation.remote());
      if (via == null) {
        List<Document> then = new ArrayList<>(stages(target, related, false));
        then.addAll(one);
        lookups.add(lookup(target, as, "rf" + number, here, there, then));
      } else {
        AtTable between = table.between(relation);
        int inner = next++;
        List<Document> then = new ArrayList<>(stages(target, related, false));
        then.addAll(one);
        List<Document> links =
            new ArrayList<>(
                stages(between, List.of(new Part(via.filter(), ReadRules.ALL, null)), false));
        links.add(
            lookup(
                target, TEMP + inner, "rf" + inner, between.columns(via.remote()), there, then));
        links.add(
            new Document(
                "$match", new Document(TEMP + inner, new Document("$ne", List.of()))));
        links.addAll(one);
        lookups.add(lookup(between, as, "rf" + number, here, between.columns(via.local()), links));
      }
      temp.add(as);
      return new Document(
          as, op.equals("$some") ? new Document("$ne", List.of()) : new Document("$size", 0));
    }
  }
}
