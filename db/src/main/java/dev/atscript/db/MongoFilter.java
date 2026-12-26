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
import java.util.function.Function;
import java.util.function.Supplier;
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

  /**
   * The filter of a client with its rules, or a condition that is made by itself: for the way all of
   * the question compares texts.
   */
  record Part(Map<String, Object> filter, ReadRules rules, Function<String, Document> made) {}

  /**
   * How to find the rows.
   *
   * @param stages null when {@code match} is all there is to it
   * @param collation how all texts are compared, or null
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

  /** Texts are the same when all their bytes are. */
  static final String BINARY = "binary";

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
  private static final Set<String> EQUALITIES = Set.of("$eq", "$ne", "$in", "$nin");

  /** The ways to compare texts, each taking more for the same than the one before. */
  private static final List<String> WAYS = List.of(BINARY, "nocase", "unicode");

  /** Longer patterns are slow, and from some length on refused. */
  private static final int MAX_PATTERN = 8000;

  /** Numbers the look-ups of a request. */
  private int next;

  /** Whose the related rows are. */
  private final Supplier<RowOwner> owner;

  private MongoFilter(Supplier<RowOwner> owner) {
    this.owner = owner;
  }

  static Where where(Map<String, Object> filter, ReadRules rules) {
    return new Where(
        null,
        filter == null || filter.isEmpty() ? List.of() : List.of(new Part(filter, rules, null)));
  }

  static Where made(Document condition) {
    return made(way -> condition);
  }

  static Where made(Function<String, Document> condition) {
    return new Where(null, List.of(new Part(null, null, condition)));
  }

  /** The condition that a field has one of some stored values, all the same way. */
  static Document exactly(AtColumn column, List<Object> values, String way) {
    Document any = new Document(column.name(), new Document("$in", values));
    return way.equals(BINARY) || values.stream().noneMatch(String.class::isInstance)
        ? any
        : new Document("$and", List.of(any, among(column.name(), patterns(values, false))));
  }

  /** A condition on groups. */
  static Document having(Map<String, Object> filter, Fields fields) {
    return Filters.walkFilter(filter, new MongoFilter(() -> null).new Visitor(fields));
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

  /** {@code owner} is whose the related rows are. */
  static Plan plan(AtTable table, Condition where, Supplier<RowOwner> owner) {
    return plan(table, where, table.view(), owner);
  }

  /**
   * @param each whether every field is to be compared its own way, with none for the whole question: it
   *     would be that of groups too, and no question may have another one than its view
   */
  static Plan plan(
      AtTable table, Condition where, boolean each, Supplier<RowOwner> owner) {
    List<Part> parts = parts(where);
    Document first = where instanceof Where some ? some.first : null;
    MongoFilter filter = new MongoFilter(owner);
    if (parts.stream().noneMatch(part -> relational(part.filter))) {
      String way = each ? BINARY : loosest(table, parts);
      List<Document> all = new ArrayList<>();
      for (Part part : parts) {
        all.add(
            part.made != null
                ? part.made.apply(way)
                : Filters.walkFilter(part.filter, filter.new Visitor(table, part.rules, way, false)));
      }
      Document match = and(all);
      return first == null
          ? new Plan(match, null, collation(way))
          : new Plan(
              null,
              match.isEmpty() ? List.of(first) : List.of(first, new Document("$match", match)),
              collation(way));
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
              if (column != null && fields.contains(column) && column.collate().equals(BINARY)) {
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

  /** The way of the field named in some conditions that takes most for the same. */
  private static String loosest(AtTable table, List<Part> parts) {
    int[] most = new int[1];
    for (Part part : parts) {
      FieldGate.eachField(
          part.filter,
          (path, value) -> {
            AtColumn column = table.columns().get(path);
            most[0] = Math.max(most[0], column == null ? 0 : WAYS.indexOf(column.collate()));
          });
    }
    return WAYS.get(most[0]);
  }

  private static Document collation(String way) {
    return way.equals(BINARY)
        ? null
        : new Document("locale", "en").append("strength", way.equals("unicode") ? 1 : 2);
  }

  // ── Texts ─────────────────────────────────────────────────────────────────

  /**
   * The patterns that stand for the texts among the values a field is compared with, where the whole
   * question compares them another way ({@code way}); null where they can be compared as they are.
   * There are none for an order, nor for texts without their accents.
   */
  static Object patterned(AtColumn column, String op, Object value, String way, boolean relational) {
    String own = column.collate();
    boolean equality = EQUALITIES.contains(op);
    if (own.equals(way)
        || !equality && !RANGES.contains(op)
        || !(value instanceof String)
            && !(value instanceof List<?> all && all.stream().anyMatch(String.class::isInstance))) {
      return null;
    }
    if (!equality && WAYS.indexOf(own) < WAYS.indexOf(way)) {
      return null;
    }
    if (!equality || own.equals("unicode")) {
      throw incomparable(column, op, relational);
    }
    boolean ignoreCase = own.equals("nocase");
    return value instanceof List<?> all
        ? patterns(all, ignoreCase)
        : patterns(List.of(value), ignoreCase).get(0);
  }

  private static RequestException incomparable(AtColumn column, String op, boolean relational) {
    String problem =
        "\"" + op + "\" on the " + column.collate() + " field \"" + column.path() + "\" "
            + (relational
                ? "cannot be combined with relational predicates on MongoDB (a pipeline with $lookup"
                    + " stages cannot apply a per-field collation)"
                : "cannot be compared with a string in a grouped query or on a view on MongoDB (neither"
                    + " can apply a per-field collation)")
            + " — only $eq / $ne / $in / $nin / $regex / $exists on a 'nocase' field and $regex /"
            + " $exists on a 'unicode' one are supported there";
    return RequestException.badRequest(
        column.path(),
        problem,
        relational ? "REL_FILTER_NOT_SUPPORTED" : "NOT_SUPPORTED",
        null);
  }

  /** Patterns for just the texts of a list, many in one, and its other values. */
  private static List<Object> patterns(List<?> values, boolean ignoreCase) {
    List<Object> out = new ArrayList<>();
    StringBuilder some = new StringBuilder();
    int[] count = new int[1];
    Runnable flush =
        () -> {
          if (count[0] > 0) {
            String any = count[0] == 1 ? some.toString() : "(?:" + some + ")";
            out.add(new BsonRegularExpression("^" + any + "\\z", ignoreCase ? "i" : ""));
          }
          some.setLength(0);
          count[0] = 0;
        };
    for (Object value : new LinkedHashSet<>(values)) {
      if (value instanceof String text) {
        String one = SPECIAL.matcher(text).replaceAll("\\\\$0").replace("\0", "\\x00");
        if (some.length() + one.length() > MAX_PATTERN) {
          flush.run();
        }
        some.append(count[0]++ == 0 ? "" : "|").append(one);
      }
    }
    flush.run();
    values.stream().filter(value -> !(value instanceof String)).forEach(out::add);
    return out;
  }

  private static Document among(String field, List<?> values) {
    return new Document(field, new Document("$in", values));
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
        before.add(part.made.apply(BINARY));
        continue;
      }
      Visitor visitor = new Visitor(table, part.rules, BINARY, true);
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

    /** How texts are compared in the whole question. */
    private final String way;

    private final boolean relational;

    private List<Document> lookups;
    private List<String> temp;

    Visitor(Fields names) {
      this.names = names;
      this.table = null;
      this.rules = ReadRules.ALL;
      this.way = BINARY;
      this.relational = false;
    }

    Visitor(AtTable table, ReadRules rules, String way, boolean relational) {
      this.names = Fields.of(table);
      this.table = table;
      this.rules = rules;
      this.way = way;
      this.relational = relational;
    }

    @Override
    public Document comparison(String path, String op, Object value) {
      AtColumn column = names.column(path);
      if (column == null) {
        return ofObject(path, op, value);
      }
      String field = column.name();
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
      Object patterns = patterned(column, op, stored, way, relational);
      if (patterns != null) {
        return matching(column, op, stored, patterns);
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

    /** A comparison of texts by patterns: alone, or where the question takes more for the same. */
    private Document matching(AtColumn column, String op, Object value, Object patterns) {
      String field = column.name();
      if (WAYS.indexOf(column.collate()) > WAYS.indexOf(way)) {
        return new Document(
            field,
            op.equals("$eq")
                ? patterns
                : new Document(op.equals("$ne") ? "$not" : op, patterns));
      }
      Document exact =
          patterns instanceof List<?> list
              ? and(List.of(new Document(field, new Document("$in", value)), among(field, list)))
              : and(List.of(new Document(field, value), new Document(field, patterns)));
      return op.equals("$ne") || op.equals("$nin") ? not(exact) : exact;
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
      related.add(new Part(RowOwner.held(target, owner), ReadRules.ALL, null));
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
                stages(
                    between,
                    List.of(
                        new Part(RowOwner.held(between, owner), ReadRules.ALL, null),
                        new Part(via.filter(), ReadRules.ALL, null)),
                    false));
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
