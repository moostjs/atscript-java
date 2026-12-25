package dev.atscript.db;

import dev.atscript.AtJson;
import dev.atscript.AtNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.Decimal128;
import org.bson.types.ObjectId;

/** Values as MongoDB keeps them, and back. */
final class MongoValues {
  private static final Pattern OBJECT_ID = Pattern.compile("[a-fA-F0-9]{24}");
  private static final Pattern DECIMAL = Pattern.compile("[+-]?\\d+(\\.\\d+)?");
  private static final int DECIMAL_DIGITS = 34;

  /** The last time a date of JavaScript can be. */
  private static final double LAST_TIME = 8.64e15;

  private MongoValues() {}

  // ── Into the database ─────────────────────────────────────────────────────

  /** A value a client gave to compare a field with. */
  static Object compared(AtColumn column, Object value) {
    return stored(column, column.loose() ? value : column.kinds().convert(value));
  }

  /** A value to compare a field with, or to store in it. */
  static Object stored(AtColumn column, Object value) {
    if (value == null || column.encrypted() || column.loose()) {
      return plain(value);
    }
    if (column.series() && value instanceof Number n) {
      return date(column.path(), n);
    }
    if (column.design().equals("decimal") && value instanceof String text) {
      return decimal(column.path(), text);
    }
    if (column.design().equals("long")) {
      String exact = Numbers.longText(value);
      return exact == null ? plain(value) : (Object) Long.valueOf(exact);
    }
    return column.type() != null && column.path().indexOf('.') < 0 && objectId(column.type()) ? id(value) : plain(value);
  }

  private static Date date(String path, Number time) {
    double millis = time.doubleValue();
    if (millis != Math.rint(millis) || Math.abs(millis) > LAST_TIME) {
      throw RequestException.invalidQuery(
          path, "Expected a time in epoch milliseconds, got " + AtJson.write(time));
    }
    return new Date((long) millis);
  }

  /** Whether it is a key MongoDB makes, or a list of those. */
  static boolean objectId(AtNode type) {
    return type.type().tags().contains("objectId") && type.type().tags().contains("mongo")
        || type.type().of() != null && objectId(type.type().of());
  }

  /** Refuses a value that is to name a document and is no key MongoDB makes. */
  static void checkId(Object value) {
    if (!(value instanceof String text) || !OBJECT_ID.matcher(text).matches()) {
      throw RequestException.invalidQuery("", AtJson.write(value) + " is no ObjectId");
    }
  }

  private static Object id(Object value) {
    if (value instanceof List<?> list) {
      return mapped(list, MongoValues::id);
    }
    return value instanceof String text && OBJECT_ID.matcher(text).matches()
        ? new ObjectId(text)
        : value;
  }

  private static Decimal128 decimal(String path, String text) {
    BigDecimal exact = new BigDecimal(Numbers.trim(text));
    if (!DECIMAL.matcher(text).matches()) {
      exact = new BigDecimal(exact.stripTrailingZeros().toPlainString());
    }
    try {
      return new Decimal128(exact);
    } catch (NumberFormatException e) {
      throw RequestException.invalidQuery(
          path,
          "\"" + text + "\" "
              + (exact.precision() > DECIMAL_DIGITS
                  ? "has more than 34 significant digits"
                  : "is beyond the exponent range of a Decimal128")
              + " — MongoDB stores a decimal as a Decimal128");
    }
  }

  /** A value as the JavaScript driver writes it: a number of 32 bits, else a floating one. */
  static Object plain(Object value) {
    if (value instanceof Number n && !(value instanceof BigDecimal)) {
      double d = n.doubleValue();
      boolean small = d == Math.rint(d) && Math.abs(d) <= Integer.MAX_VALUE;
      return small && !(d == 0 && 1 / d < 0) ? (Object) (int) d : (Object) d;
    }
    if (value instanceof String text) {
      return whole(text);
    }
    if (value instanceof List<?> list) {
      return mapped(list, MongoValues::plain);
    }
    if (value instanceof Map<?, ?> map) {
      Document out = new Document();
      map.forEach((key, one) -> out.put(whole((String) key), plain(one)));
      return out;
    }
    return value;
  }

  /** Half of a character is no text: the driver would store bytes no other one can read. */
  private static String whole(String text) {
    for (int i = 0; i < text.length(); i++) {
      if (Character.isSurrogate(text.charAt(i))) {
        return new String(
                text.getBytes(java.nio.charset.StandardCharsets.UTF_16BE),
                java.nio.charset.StandardCharsets.UTF_16BE);
      }
    }
    return text;
  }

  private static List<Object> mapped(
      List<?> list, java.util.function.UnaryOperator<Object> each) {
    List<Object> out = new ArrayList<>(list.size());
    list.forEach(one -> out.add(each.apply(one)));
    return out;
  }

  // ── Out of it ─────────────────────────────────────────────────────────────

  /** A stored value as clients get it; {@code column} may be null inside of JSON. */
  static Object read(AtColumn column, Object value) {
    if (column != null
        && column.point()
        && value instanceof Document point
        && point.get("coordinates") instanceof List<?> at) {
      return mapped(at, one -> read(null, one));
    }
    if (value instanceof Date time && column != null && column.series()) {
      return time.getTime();
    }
    if (value instanceof Integer n) {
      return exact(column) ? n.toString() : (Object) n.longValue();
    }
    if (value instanceof Long n) {
      return exact(column) ? n.toString() : (Object) Numbers.number(n.doubleValue());
    }
    if (value instanceof Double n) {
      return Numbers.number(n);
    }
    if (value instanceof Decimal128 n) {
      return n.isFinite() && !(n.isNegative() && n.toString().matches("-0(E.*|\\.0*)?"))
          ? n.bigDecimalValue().toPlainString()
          : n.toString();
    }
    if (value instanceof ObjectId id) {
      return id.toHexString();
    }
    if (value instanceof List<?> list) {
      return mapped(list, one -> read(column, one));
    }
    if (value instanceof Document map) {
      Document out = new Document();
      map.forEach((key, one) -> out.put(key, read(null, one)));
      return out;
    }
    return value;
  }

  private static boolean exact(AtColumn column) {
    return column != null && column.design().equals("long");
  }

  /** The value at a dotted path of a document, or null. */
  static Object at(Document document, String path) {
    Object at = document;
    for (String name : path.split("\\.")) {
      if (!(at instanceof Document inside)) {
        return null;
      }
      at = inside.get(name);
    }
    return at;
  }
}
