package dev.atscript.db;

import java.util.ArrayList;
import java.util.List;

/** A statement with {@code ?} for each parameter. */
public record Sql(String text, List<Object> params) implements Condition {
  /** A parameter that is an SQL array. (A list is a JSON value.) */
  public record Array(List<Object> values) {}

  static final Sql ALWAYS = new Sql("1=1", List.of());
  static final Sql NEVER = new Sql("0=1", List.of());

  /** No text at all. */
  static final Sql NOTHING = new Sql("", List.of());

  static Sql join(List<Sql> parts, String separator, String before, String after) {
    StringBuilder text = new StringBuilder(before);
    List<Object> params = new ArrayList<>();
    for (int i = 0; i < parts.size(); i++) {
      text.append(i > 0 ? separator : "").append(parts.get(i).text);
      params.addAll(parts.get(i).params);
    }
    return new Sql(text.append(after).toString(), params);
  }

  /** Both conditions, or the one there is. */
  Sql and(Sql other) {
    return other == ALWAYS ? this : this == ALWAYS ? other : join(List.of(this, other), " AND ", "", "");
  }

  @Override
  public Condition and(Condition other) {
    // (that of all rows meets those of every database)
    return this == ALWAYS ? other : other == ALWAYS ? this : and((Sql) other);
  }

  /** The statement with more text after it. */
  Sql then(String more) {
    return new Sql(text + more, params);
  }

  static String quote(String name) {
    return "\"" + name.replace("\"", "\"\"") + "\"";
  }
}
