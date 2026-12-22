package dev.atscript.db;

import dev.atscript.Bind;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A row an action is about: the fields of its id, and those the action {@linkplain
 * TableAction.Builder#fields names}. A field the request may not see is null.
 */
public final class ActionRow {
  /** The id the client named it by. */
  final Map<String, Object> given;

  final Map<String, Object> values;
  private final List<String> id;
  private final List<String> fields;

  /** {@code given} is null for a row that no request names, as in a list. */
  ActionRow(
      Map<String, Object> given, Map<String, Object> values, List<String> id, List<String> fields) {
    this.id = id;
    this.fields = fields;
    this.values = values;
    this.given = given == null ? id() : given;
  }

  /** The fields clients address the row by, whatever key this request used. */
  public Map<String, Object> id() {
    Map<String, Object> out = new LinkedHashMap<>();
    id.forEach(field -> out.put(field, values.get(field)));
    return out;
  }

  /**
   * The value of a field ({@code address.city}) as JSON has it: exact numbers and 64-bit integers are
   * text.
   *
   * @throws IllegalArgumentException for one the action does not name
   */
  public Object get(String path) {
    if (!id.contains(path) && !named(path)) {
      throw new IllegalArgumentException(
          "The action does not name \"" + path + "\" among the fields it reads");
    }
    return Values.at(values, path);
  }

  private boolean named(String path) {
    for (String field : fields) {
      if (path.startsWith(field)
          && (path.length() == field.length() || path.charAt(field.length()) == '.')) {
        return true;
      }
    }
    return false;
  }

  public String string(String path) {
    return Bind.string(get(path));
  }

  public Boolean bool(String path) {
    return Bind.bool(get(path));
  }

  /** A {@code number} field without a fraction. */
  public Long integer(String path) {
    return Bind.integer(get(path));
  }

  public Double number(String path) {
    return Bind.number(get(path));
  }

  public BigDecimal decimal(String path) {
    return Bind.decimal(get(path));
  }

  /** A {@code long} field. */
  public Long int64(String path) {
    return Bind.int64(get(path));
  }

  @Override
  public String toString() {
    return values.toString();
  }
}
