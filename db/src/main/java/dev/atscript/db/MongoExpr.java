package dev.atscript.db;

import dev.atscript.query.FilterVisitor;
import dev.atscript.query.RegExpValue;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import org.bson.BsonRegularExpression;
import org.bson.Document;
import org.bson.types.Decimal128;

/**
 * Makes conditions and arithmetic into expressions. A condition holds for the documents the same
 * filter finds: also one on a list, which holds when it does for any of its values.
 */
final class MongoExpr implements FilterVisitor<Document> {
  private static final Document YES = new Document("$literal", true);
  private static final Document NO = new Document("$literal", false);

  private final MongoFilter.Fields fields;

  MongoExpr(MongoFilter.Fields fields) {
    this.fields = fields;
  }

  static Document of(String operator, Object... args) {
    return new Document(operator, Arrays.asList(args));
  }

  /** (a missing value is less than null, and any other one more) */
  static Document isNull(Object value) {
    return of("$lte", value, null);
  }

  static Document notNull(Object value) {
    return of("$gt", value, null);
  }

  /** A value, with null for a missing one. */
  static Document orNull(Object value) {
    return of("$ifNull", value, null);
  }

  static Document when(Object condition, Object then, Object otherwise) {
    return of("$cond", condition, then, otherwise);
  }

  static Document converted(Object value, String to) {
    return new Document(
        "$convert",
        new Document("input", value).append("to", to).append("onError", null).append("onNull", null));
  }

  // ── Arithmetic ────────────────────────────────────────────────────────────

  /** Arithmetic in floating point, whatever the fields hold; nothing over zero. */
  static Object arithmetic(Object expr, Function<String, String> names) {
    if (expr instanceof Number n) {
      return n.doubleValue();
    }
    if (expr instanceof String name) {
      return new Document("$toDouble", "$" + names.apply(name));
    }
    Map<String, Object> node = Values.object(expr);
    List<Object> args = new ArrayList<>();
    ((List<?>) node.get("$args")).forEach(arg -> args.add(arithmetic(arg, names)));
    String op = (String) node.get("$op");
    if (op.equals("coalesce")) {
      Object out = args.get(args.size() - 1);
      for (int i = args.size() - 2; i >= 0; i--) {
        out = of("$ifNull", args.get(i), out);
      }
      return out;
    }
    if (args.size() == 1) {
      return of("$multiply", -1, args.get(0));
    }
    return switch (op) {
      case "+" -> new Document("$add", args);
      case "-" -> new Document("$subtract", args);
      case "*" -> new Document("$multiply", args);
      default ->
          of(
              "$divide", args.get(0), when(of("$eq", args.get(1), 0), null, args.get(1)));
    };
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  @Override
  public Document comparison(String path, String op, Object value) {
    AtColumn column = fields.column(path);
    if (column == null) {
      boolean present = op.equals("$ne") || op.equals("$exists") && (Boolean) value;
      List<Document> parts =
          fields.below(path).stream()
              .map(leaf -> present ? notNull("$" + leaf.name()) : isNull("$" + leaf.name()))
              .toList();
      return present ? or(parts) : and(parts);
    }
    String field = "$" + column.name();
    if (value instanceof RegExpValue regex) {
      Document match = matches(column, field, regex.source(), regex.flags());
      return op.equals("$ne") ? not(match) : match;
    }
    switch (op) {
      case "$regex" -> {
        MongoFilter.Pattern pattern = MongoFilter.pattern(value);
        return matches(column, field, pattern.source(), pattern.flags());
      }
      case "$exists" -> {
        return (Boolean) value ? not(equal(field, null)) : equal(field, null);
      }
      case "$size" -> {
        return when(
            new Document("$isArray", field),
            of("$eq", new Document("$size", field), MongoValues.plain(value)),
            false);
      }
      default -> {}
    }
    Object given = MongoFilter.operand(column, op, value);
    Object patterns = MongoFilter.patterned(column, op, given, MongoFilter.BINARY, false);
    Object stored = patterns == null ? given : patterns;
    return switch (op) {
      case "$eq" -> equal(field, stored);
      case "$ne" -> not(equal(field, stored));
      case "$in", "$nin" -> {
        List<?> values = stored instanceof List<?> list ? list : Arrays.asList(stored);
        List<Document> any = new ArrayList<>();
        values.forEach(one -> any.add(equal(field, one)));
        yield op.equals("$in") ? or(any) : not(or(any));
      }
      case "$gt", "$gte", "$lt", "$lte" -> {
        if (stored == null) {
          yield op.endsWith("e") ? equal(field, null) : NO;
        }
        yield each(field, one -> of("$and", sameKind(one, stored), of(op, one, literal(stored))));
      }
      default ->
          throw RequestException.invalidQuery(
              "$select", "Operator \"" + op + "\" is not supported in a $where condition");
    };
  }

  private static Document equal(String field, Object value) {
    if (value == null) {
      return when(new Document("$isArray", field), of("$in", null, field), isNull(field));
    }
    if (value instanceof BsonRegularExpression pattern) {
      return each(field, one -> texts(one, pattern.getPattern(), pattern.getOptions()));
    }
    Document same = of("$eq", field, literal(value));
    return value instanceof List
        ? same
        : when(new Document("$isArray", field), of("$in", literal(value), field), same);
  }

  /** (a text could be the name of a field, and an object an expression) */
  private static Object literal(Object value) {
    boolean read = value instanceof String text ? text.startsWith("$") : !(value instanceof Number);
    return read ? new Document("$literal", value) : value;
  }

  private static Document each(String field, Function<String, Document> test) {
    Document some =
        new Document("input", field).append("as", "v").append("in", test.apply("$$v"));
    return when(
        new Document("$isArray", field),
        of("$anyElementTrue", new Document("$map", some)),
        test.apply(field));
  }

  private static Document sameKind(String field, Object value) {
    return value instanceof Number || value instanceof Decimal128
        ? new Document("$isNumber", field)
        : of("$eq", new Document("$type", field), new Document("$type", literal(value)));
  }

  private static Document matches(AtColumn column, String field, String source, String flags) {
    return column.kinds().integerText()
        ? digits(field, source, flags)
        : each(field, one -> texts(one, source, flags));
  }

  private static Document texts(String field, String source, String flags) {
    return when(
        of("$eq", new Document("$type", field), "string"), match(field, source, flags), false);
  }

  private static Document match(Object input, String source, String flags) {
    Document match = new Document("input", input).append("regex", source);
    String options = flags.replaceAll("[^imsx]", "");
    if (!options.isEmpty()) {
      match.append("options", options);
    }
    return new Document("$regexMatch", match);
  }

  /** The digits of a whole number: a floating one would be written with an exponent. */
  static Document digits(String field, String source, String flags) {
    return match(new Document("$toString", converted(field, "long")), source, flags);
  }

  @Override
  public Document and(List<Document> parts) {
    return parts.isEmpty() ? YES : parts.size() == 1 ? parts.get(0) : new Document("$and", parts);
  }

  @Override
  public Document or(List<Document> parts) {
    return parts.isEmpty() ? NO : parts.size() == 1 ? parts.get(0) : new Document("$or", parts);
  }

  @Override
  public Document not(Document part) {
    return of("$not", part);
  }
}
