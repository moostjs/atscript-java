package dev.atscript.query;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import dev.atscript.Undefined;
import dev.atscript.internal.JsValues;
import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;

/**
 * Every result in the golden corpus, reproduced as JSON text, and every error message. {@code
 * -Pconformance.dirs=a,b} runs other corpora written by {@code conformance/query.ts} too.
 */
class QueryConformanceTest {
  private static final Path COMMITTED = Path.of("../conformance/golden/query");

  @TestFactory
  Stream<DynamicTest> reproduces() throws IOException {
    List<Path> dirs = new ArrayList<>(List.of(COMMITTED));
    for (String dir : System.getProperty("conformance.dirs", "").split(",")) {
      if (!dir.isBlank()) {
        dirs.add(Path.of(dir));
      }
    }
    List<Path> files = new ArrayList<>();
    for (Path dir : dirs) {
      try (Stream<Path> children = Files.list(dir)) {
        children.filter(file -> file.toString().endsWith(".json")).sorted().forEach(files::add);
      }
    }
    assertTrue(files.size() >= 5, "no corpus: run node conformance/query.ts");
    return files.stream()
        .map(file -> DynamicTest.dynamicTest(file.getFileName().toString(), () -> check(file)));
  }

  private static void check(Path file) throws IOException {
    List<String> differences = new ArrayList<>();
    Map<String, Integer> counts = new TreeMap<>();
    int failed = 0;
    List<?> cases = (List<?>) AtJson.parse(Files.readString(file));
    for (Object item : cases) {
      List<?> row = (List<?>) item;
      String fn = (String) row.get(0);
      String expected = AtJson.write(row.get(2));
      String got = AtJson.write(run(fn, (List<?>) decode(row.get(1))));
      counts.merge(fn, 1, Integer::sum);
      if (!expected.equals(got) && ++failed <= 8) {
        differences.add(
            fn + " " + AtJson.write(row.get(1)) + "\n  expected " + expected + "\n  got      " + got);
      }
    }
    System.out.println(file.getFileName() + ": " + cases.size() + " cases " + counts);
    assertEquals("", String.join("\n", differences), failed + " of " + cases.size() + " differ");
    assertTrue(cases.size() > 100);
  }

  private static Object run(String fn, List<?> args) {
    try {
      return Values.entry("ok", encode(call(fn, args)));
    } catch (IllegalArgumentException e) {
      return Values.entry("error", e.getMessage());
    }
  }

  // ── The functions ─────────────────────────────────────────────────────────

  private static Object arg(List<?> args, int i) {
    return i < args.size() ? args.get(i) : Undefined.INSTANCE;
  }

  private static String text(List<?> args, int i, String otherwise) {
    Object value = arg(args, i);
    return value == Undefined.INSTANCE ? otherwise : JsValues.string(value);
  }

  /** (a value that is no object has no properties, as for JavaScript) */
  private static Map<String, Object> object(Object value) {
    Map<String, Object> object = Values.object(value);
    return object == null ? new LinkedHashMap<>() : object;
  }

  private static Object call(String fn, List<?> args) {
    Object first = arg(args, 0);
    Map<String, Object> options = object(arg(args, 1));
    return switch (fn) {
      case "query" -> query((String) first);
      case "parseUrl" -> QueryUrl.parseUrl((String) first);
      case "splitUrlSegments" -> QueryUrl.splitUrlSegments((String) first);
      case "isPrimitive" -> Filters.isPrimitive(first);
      case "isPlainObject" -> Filters.isPlainObject(first);
      case "isLogicalKey" -> Filters.isLogicalKey((String) first);
      case "isRelationOp" -> Filters.isRelationOp((String) first);
      case "isRelationPredicate" -> Filters.isRelationPredicate(first);
      case "hasRelationOp" -> Filters.hasRelationOp(first);
      case "walkFilter" -> Filters.walk(first, new Trace());
      case "walkRelations" -> Filters.walk(first, new RelationTrace());
      case "computeInsights" -> {
        Object controls = arg(args, 1) == Undefined.INSTANCE ? null : arg(args, 1);
        List<Object> out = new ArrayList<>();
        out.add(Insights.compute(first, controls));
        out.add(controls);
        yield out;
      }
      case "getInsights" -> Insights.of(object(first));
      case "isNullsPlacement" -> Aggregates.isNullsPlacement(first);
      case "isAggregateFn" -> Aggregates.isAggregateFn(first);
      case "isAggregateExpr" -> Aggregates.isAggregateExpr(first);
      case "isBucketExpr" -> Aggregates.isBucketExpr(first);
      case "isAggregateOfExpr" -> Aggregates.isAggregateOfExpr(first);
      case "isSelectArithExpr" -> Aggregates.isSelectArithExpr(first);
      case "resolveAlias" -> Aggregates.resolveAlias(object(first));
      case "groupByFields" -> Aggregates.groupByFields(object(first));
      case "validateAggregateExpr" ->
          Aggregates.validateAggregateExpr(object(first), fns(options));
      case "resolveBuckets" -> Aggregates.resolveBuckets(object(first), options(options));
      case "resolveNested" -> Aggregates.resolveNested(object(first), options(options));
      case "parseArith" -> Arith.parseArith((String) first);
      case "formatArith" -> Arith.formatArith(first, Values.truthy(options.get("encodePlus")));
      case "arithNames" -> Arith.arithNames(first);
      case "arithNullable" -> {
        Function<Object, Object> nullable = function(arg(args, 1));
        yield Arith.arithNullable(first, name -> Values.truthy(nullable.apply(name)));
      }
      case "validateArith" -> Arith.validateArith(first);
      case "arithAdd" -> Arith.arithAdd(args.toArray());
      case "arithMul" -> Arith.arithMul(args.toArray());
      case "bucketLabel" ->
          CalendarBuckets.bucketLabel(
              first instanceof Number n ? n : null,
              text(args, 1, null),
              text(args, 2, "UTC"),
              text(args, 3, "mon"));
      case "nextBucketLabel" -> {
        // (its older form takes the week start alone)
        Map<String, Object> next = Values.object(arg(args, 2));
        yield CalendarBuckets.nextBucketLabel(
            String.valueOf(first),
            text(args, 1, null),
            next == null ? "UTC" : (String) next.getOrDefault("tz", "UTC"),
            next == null ? text(args, 2, "mon") : (String) next.getOrDefault("weekStart", "mon"));
      }
      case "bucketSeries" -> {
        Map<String, Object> series = object(arg(args, 3));
        yield CalendarBuckets.bucketSeries(
            (String) first,
            text(args, 1, null),
            text(args, 2, null),
            (String) series.getOrDefault("tz", "UTC"),
            (String) series.getOrDefault("weekStart", "mon"),
            ((Number) series.getOrDefault("maxLength", 100_000)).intValue());
      }
      case "bucketStartInstant" ->
          CalendarBuckets.bucketStartInstant(String.valueOf(first), text(args, 1, "UTC"));
      case "checkTimeZone" -> CalendarBuckets.checkTimeZone(first);
      default -> throw new AssertionError(fn);
    };
  }

  private static Object query(String text) {
    Map<String, Object> out = new LinkedHashMap<>(QueryUrl.parseUrl(text));
    Map<String, Object> filter = object(out.get("filter"));
    Map<String, Object> controls = object(out.get("controls"));
    if (!filter.isEmpty()) {
      out.put("walked", Filters.walkFilter(filter, new RelationTrace()));
    }
    if (controls.containsKey("$groupBy")) {
      out.put("fields", Aggregates.groupByFields(controls));
    }
    if (controls.containsKey("$select") || controls.containsKey("$rowOrder")) {
      out.put("resolved", Aggregates.resolveBuckets(controls, ResolveOptions.DEFAULT));
    }
    if (controls.containsKey("$from")) {
      out.put("nested", Aggregates.resolveNested(controls, ResolveOptions.DEFAULT));
    }
    return out;
  }

  private static class Trace implements FilterVisitor<Object> {
    @Override
    public Object comparison(String field, String op, Object value) {
      List<Object> out = new ArrayList<>(List.of(field, op));
      out.add(value);
      return out;
    }

    @Override
    public Object and(List<Object> children) {
      return Values.entry("and", children);
    }

    @Override
    public Object or(List<Object> children) {
      return Values.entry("or", children);
    }

    @Override
    public Object not(Object child) {
      return Values.entry("not", child);
    }
  }

  private static final class RelationTrace extends Trace {
    @Override
    public Object relation(String field, String op, Map<String, Object> operand) {
      return comparison(field, op, operand);
    }
  }

  private static List<String> fns(Map<String, Object> options) {
    return options.get("fns") instanceof List<?> fns
        ? fns.stream().map(String.class::cast).toList()
        : null;
  }

  private static ResolveOptions options(Map<String, Object> options) {
    ResolveOptions out = ResolveOptions.DEFAULT;
    if (options.get("aggregate") instanceof Boolean aggregate) {
      out = out.aggregate(aggregate);
    }
    if (fns(options) != null) {
      out = out.fns(fns(options));
    }
    if (options.get("isField") instanceof Function<?, ?> isField) {
      out = out.isField(name -> Values.truthy(function(isField).apply(name)));
    }
    if (options.get("isNumericField") instanceof Function<?, ?> isNumeric) {
      out =
          out.isNumericField(
              name -> function(isNumeric).apply(name) instanceof Boolean b ? b : null);
    }
    return out;
  }

  // ── Values the corpus tags ────────────────────────────────────────────────

  @SuppressWarnings("unchecked")
  private static Function<Object, Object> function(Object value) {
    return (Function<Object, Object>) value;
  }

  private static Object decode(Object value) {
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>();
      list.forEach(item -> out.add(decode(item)));
      return out;
    }
    Map<String, Object> object = Values.object(value);
    if (object == null) {
      return value;
    }
    if (!(object.get("~") instanceof String kind)) {
      Map<String, Object> out = new LinkedHashMap<>();
      object.forEach((key, item) -> out.put(key, decode(item)));
      return out;
    }
    return switch (kind) {
      case "undefined" -> Undefined.INSTANCE;
      case "bigint" -> new BigInteger((String) object.get("value"));
      case "regexp" -> new RegExpValue((String) object.get("source"), (String) object.get("flags"));
      case "map" -> {
        Insights out = new Insights();
        for (Object item : (List<?>) object.get("entries")) {
          List<?> entry = (List<?>) item;
          ((List<?>) entry.get(1)).forEach(op -> out.add((String) entry.get(0), (String) op));
        }
        yield out;
      }
      case "object" -> new Leaf();
      case "function" -> {
        Map<Object, Object> table = new HashMap<>();
        for (Object row : (List<?>) object.get("table")) {
          table.put(((List<?>) row).get(0), decode(((List<?>) row).get(1)));
        }
        Function<Object, Object> out = table::get;
        yield out;
      }
      default -> Values.toNumber(kind);
    };
  }

  /** An instance of some class: a leaf of a filter. */
  private static final class Leaf {}

  private static Object encode(Object value) {
    if (value == Undefined.INSTANCE) {
      return Values.entry("~", "undefined");
    }
    if (value instanceof BigInteger) {
      Map<String, Object> out = Values.entry("~", "bigint");
      out.put("value", value.toString());
      return out;
    }
    if (value instanceof Number n && !Double.isFinite(n.doubleValue())) {
      return Values.entry("~", JsValues.number(n.doubleValue()));
    }
    if (value instanceof RegExpValue regex) {
      Map<String, Object> out = Values.entry("~", "regexp");
      out.put("source", regex.source());
      out.put("flags", regex.flags());
      return out;
    }
    if (value instanceof Leaf) {
      return Values.entry("~", "object");
    }
    if (value instanceof Insights insights) {
      List<Object> entries = new ArrayList<>();
      insights.forEach((field, ops) -> entries.add(List.of(field, new ArrayList<Object>(ops))));
      Map<String, Object> out = Values.entry("~", "map");
      out.put("entries", entries);
      return out;
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>();
      list.forEach(item -> out.add(encode(item)));
      return out;
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>();
      map.forEach((key, item) -> out.put((String) key, encode(item)));
      return out;
    }
    return value;
  }
}
