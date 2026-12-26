package dev.atscript.db;

import dev.atscript.AtNode;
import dev.atscript.Normalizer;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/**
 * Whose rows a request may reach in tables with {@code @db.table.ownedBy}: what {@link Database#of} and
 * {@link Database#ofAll} say once for all, a controller finds out anew for each request.
 */
public final class RowOwner {
  /**
   * Whose rows a table or a view holds.
   *
   * @param fields those that name the owner, or null when it holds the rows of several and cannot tell
   *     them apart
   * @param problem why not, else null
   */
  record Ownership(List<Field> fields, String problem) {
    static Ownership of(Map<String, Object> layout) {
      if (layout == null) {
        return null;
      }
      List<?> fields = (List<?>) layout.get("fields");
      return new Ownership(
          fields == null
              ? null
              : fields.stream()
                  .map(Values::object)
                  .map(field -> new Field((String) field.get("name"), (String) field.get("path")))
                  .toList(),
          (String) layout.get("problem"));
    }

    private Set<String> names() {
      return fields.stream().map(Field::name).collect(Collectors.toSet());
    }
  }

  /**
   * @param name what an owner calls it: a view may show it under another name
   * @param path the field of the table or view that holds it
   */
  record Field(String name, String path) {}

  /** The rows of all owners, on purpose. */
  public static final RowOwner ALL = new RowOwner(null);

  private final Map<String, Object> values;

  /** What the rows of a table hold then, by path. */
  private final Map<AtTable, Map<String, Object>> known = new ConcurrentHashMap<>();

  private RowOwner(Map<String, Object> values) {
    this.values = values;
  }

  /**
   * The owner with these values, by the names of its fields.
   *
   * @throws RequestException {@code OWNER_INVALID} for none, or a value that names nobody: it is never
   *     taken for "all"
   */
  static RowOwner of(Map<?, ?> given) {
    if (given == null || given.isEmpty()) {
      throw invalid(
          "The owner must name its fields, such as Map.of(\"tenantId\", id), got "
              + shapeOf(given));
    }
    Map<String, Object> values = new LinkedHashMap<>();
    given.forEach((name, value) -> values.put((String) name, checked((String) name, value)));
    return new RowOwner(values);
  }

  /**
   * The owner of the rows of one table.
   *
   * @param given a value, or {@link #ALL}; a map by names for an owner of several fields, for one of
   *     one field if you like, and for a table without an owner: its related rows may have one
   * @throws RequestException {@code OWNER_INVALID} for anything else: it is never taken for all; {@code
   *     OWNER_MISSING} for a view that cannot tell owners apart
   */
  public static RowOwner of(AtTable table, Object given) {
    if (given == ALL) {
      return ALL;
    }
    Ownership ownership = table.ownership();
    if (ownership == null) {
      if (!(given instanceof Map<?, ?> named)) {
        throw invalid(
            "\"" + table.name() + "\" has no owner itself: that of its related rows must name its"
                + " fields, as Map.of(\"tenantId\", id)");
      }
      return of(named);
    }
    if (ownership.fields() == null) {
      throw RequestException.noOwner("OWNER_MISSING", missing(table));
    }
    RowOwner out;
    if (ownership.fields().size() == 1 && !(given instanceof Map)) {
      String name = ownership.fields().get(0).name();
      out = new RowOwner(Map.of(name, checked(name, given)));
    } else {
      out = of(given instanceof Map<?, ?> named ? named : null);
      if (!out.values.keySet().equals(ownership.names())) {
        throw invalid(
            "The owner of \"" + table.name() + "\" has the fields " + ownership.names() + ", got "
                + out.values.keySet());
      }
    }
    out.held(table);
    return out;
  }

  private static RequestException invalid(String message) {
    return RequestException.noOwner("OWNER_INVALID", message);
  }

  private static Object checked(String name, Object value) {
    if (names(value)) {
      return value;
    }
    throw invalid(
        "The owner needs a value for \"" + name
            + "\": a number, or a text without blanks around it, got " + shapeOf(value));
  }

  /** What a value is, never its content: it may come from a request. */
  private static String shapeOf(Object value) {
    if (value == null) {
      return "null";
    }
    if (value instanceof String text) {
      return text.isBlank()
          ? "an empty text"
          : text.equals(Numbers.trim(text))
              ? "a text that is no valid Unicode"
              : "a text with blanks around it";
    }
    return value instanceof Map<?, ?> map && map.isEmpty()
        ? "an empty map"
        : "a " + value.getClass().getSimpleName();
  }

  /**
   * Whether a value can name an owner. Some databases find {@code acme} for {@code "acme "}, and all
   * store the same character for any half of a surrogate pair.
   */
  static boolean names(Object value) {
    if (value instanceof Number number) {
      return Double.isFinite(number.doubleValue());
    }
    return value instanceof String text
        && !text.isEmpty()
        && Numbers.trim(text).equals(text)
        && text.codePoints()
            .noneMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE);
  }

  /** Whether these are the rows of all owners. */
  public boolean all() {
    return values == null;
  }

  /**
   * A database for the rows of an owner that is asked for with each statement: a controller tells by it
   * whose the current request is. While it gives null no row of an owner is reached.
   */
  public static Database database(Database database, Supplier<RowOwner> owner) {
    return new OwnedDatabase(database, owner, true);
  }

  /**
   * Refuses a database for an owner with other fields than those a table belongs to.
   *
   * @throws RequestException {@code OWNER_INVALID}
   */
  static void check(AtTable table, Database database) {
    if (table.ownership() == null || table.ownership().fields() == null || changes(database)) {
      return;
    }
    RowOwner owner = OwnedDatabase.owner(database).get();
    if (owner != null && !owner.all() && !table.ownership().names().equals(owner.values.keySet())) {
      throw invalid(
          "\"" + table.name() + "\" belongs to " + table.ownership().names()
              + ", this database is bound to " + owner.values.keySet());
    }
  }

  /** Whether the owner of a database may be another one with each statement. */
  public static boolean changes(Database database) {
    return database instanceof OwnedDatabase owned && owned.changes;
  }

  /** Why somebody has to say whose rows of a table a request is about. */
  public static String needed(AtTable table) {
    Ownership ownership = table.ownership();
    return ownership.fields() == null
        ? "\"" + table.name() + "\" holds the rows of several owners and cannot tell them apart: "
            + ownership.problem()
        : "the rows of \"" + table.name() + "\" belong to owners (@db.table.ownedBy "
            + ownership.fields().stream().map(Field::name).collect(Collectors.joining(", ")) + ")";
  }

  // ── The rows of a table ───────────────────────────────────────────────────

  /**
   * What each row of a table holds, by path. Empty for a table that belongs to nobody, and for the
   * rows of all.
   *
   * @param owner gives null where nobody said whose rows are meant
   * @throws RequestException {@code OWNER_MISSING} for a table with an owner that was not named
   */
  static Map<String, Object> held(AtTable table, Supplier<RowOwner> owner) {
    if (table.ownership() == null) {
      return Map.of();
    }
    RowOwner now = owner.get();
    if (now == null) {
      throw RequestException.noOwner("OWNER_MISSING", missing(table));
    }
    return now.held(table);
  }

  private Map<String, Object> held(AtTable table) {
    if (all()) {
      return Map.of();
    }
    Map<String, Object> out = known.get(table);
    if (out == null) {
      out = find(table);
      known.put(table, out);
    }
    return out;
  }

  private Map<String, Object> find(AtTable table) {
    Ownership ownership = table.ownership();
    if (ownership.fields() == null) {
      throw RequestException.noOwner("OWNER_MISSING", missing(table));
    }
    if (!ownership.names().equals(values.keySet())) {
      throw RequestException.noOwner(
          "OWNER_MISSING",
          "\"" + table.name() + "\" belongs to " + ownership.names()
              + ", the owner here is known by " + values.keySet());
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (Field field : ownership.fields()) {
      Object value = stored(table, field, values.get(field.name()));
      if (value == null) {
        throw invalid("The owner is no valid value of \"" + field.name() + "\"");
      }
      out.put(field.path(), value);
    }
    return out;
  }

  /**
   * What the rows of a table hold that rows of this owner may refer to: the same values, as far as
   * both know the fields. Null where they have none in common.
   */
  Map<String, Object> shared(AtTable table) {
    if (all() || table.ownership() == null || table.ownership().fields() == null) {
      return null;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (Field field : table.ownership().fields()) {
      if (values.containsKey(field.name())) {
        // (null, for a value the field cannot hold: that of no row)
        out.put(field.path(), stored(table, field, values.get(field.name())));
      }
    }
    return out.isEmpty() ? null : out;
  }

  /** A value as a field stores it, or null when it is none of the field. */
  static Object stored(AtTable table, Field field, Object value) {
    AtColumn column = table.columns().get(field.path());
    Object given = value;
    if (column.design().equals("string")) {
      if (!(value instanceof String)) {
        return null;
      }
    } else if (value instanceof Number number) {
      // (as numbers of clients come)
      double exact = number.doubleValue();
      if ((number instanceof Long || number instanceof BigInteger)
          && new BigDecimal(exact).compareTo(new BigDecimal(number.toString())) != 0) {
        // (rounded it would be that of somebody else)
        return null;
      }
      given = exact == Math.rint(exact) && Math.abs(exact) < 0x1p53 ? (Number) (long) exact : exact;
    } else {
      return null;
    }
    AtNode type = column.type();
    Object out = Normalizer.normalize(type, given);
    return type.validator().validate(out).isEmpty() ? out : null;
  }

  /** Why the rows of a table cannot be reached without an owner. */
  private static String missing(AtTable table) {
    Ownership ownership = table.ownership();
    return ownership.fields() == null
        ? "\"" + table.name() + "\" cannot be read for one owner: " + ownership.problem()
            + " — ofAll() reads the rows of all owners"
        : "The rows of \"" + table.name() + "\" belong to an owner (@db.table.ownedBy "
            + ownership.names() + ") — say whose you mean with of(…) of the database, or ofAll() for"
            + " all of them";
  }
}
