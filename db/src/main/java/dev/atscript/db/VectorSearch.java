package dev.atscript.db;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** Finds the rows of a table whose meaning is nearest to a text, by {@code @db.search.vector}. */
final class VectorSearch {
  /** How far two lists of numbers are apart. */
  private enum Metric {
    COSINE("<=>"),
    EUCLIDEAN("<->"),
    /** (the database gives the negative one, so that less is nearer) */
    DOT_PRODUCT("<#>");

    final String operator;

    Metric(String operator) {
      this.operator = operator;
    }

    static Metric of(String name) {
      return switch (String.valueOf(name)) {
        case "euclidean" -> EUCLIDEAN;
        case "dotProduct" -> DOT_PRODUCT;
        default -> COSINE;
      };
    }

    /** What clients get: more is nearer, 1 is the same for most. */
    double score(double distance) {
      return switch (this) {
        case COSINE -> 1 - distance / 2;
        case EUCLIDEAN -> 1 / (1 + distance);
        case DOT_PRODUCT -> (1 - distance) / 2;
      };
    }

    /** The distance of the least score, or null when every row has as much. */
    Double most(double score) {
      return switch (this) {
        case COSINE -> 2 * (1 - score);
        case EUCLIDEAN -> score > 0 ? 1 / score - 1 : null;
        case DOT_PRODUCT -> 1 - 2 * score;
      };
    }
  }

  /** An index over the numbers of a field; {@code least} is the score rows need, or null. */
  private record Index(
      String name, String description, AtColumn column, Metric metric, Double least) {}

  private record Near(Index index, String vector, Double most) implements Ranking {
    @Override
    public Sql select(String columns, Sql from) {
      List<Object> params = new ArrayList<>();
      params.add(vector);
      params.addAll(from.params());
      String text =
          " FROM (SELECT " + columns + "(" + Sql.quote(index.column.name()) + " "
              + index.metric.operator + " ?::vector) AS " + DISTANCE + from.text()
              + ") AS \"_v\" WHERE " + DISTANCE + " IS NOT NULL";
      if (most != null) {
        text += " AND " + DISTANCE + " <= ?";
        params.add(most);
      }
      return new Sql(text, params);
    }

    @Override
    public void tell(Map<String, Object> row, Object distance) {
      double score =
          distance instanceof Number n ? index.metric.score(n.doubleValue()) : Double.NaN;
      row.put("$score", Double.isFinite(score) ? Numbers.number(score) : null);
    }
  }

  private final AtTable table;
  private final List<Index> indexes = new ArrayList<>();

  VectorSearch(AtTable table, List<?> indexes) {
    this.table = table;
    for (Object raw : indexes) {
      Map<String, Object> index = Values.object(raw);
      this.indexes.add(
          new Index(
              (String) index.get("name"),
              (String) index.get("description"),
              table.columns().get((String) index.get("path")),
              Metric.of((String) index.get("similarity")),
              index.get("threshold") instanceof Number n ? n.doubleValue() : null));
    }
  }

  // ── What clients are told ─────────────────────────────────────────────────

  boolean exists() {
    return !indexes.isEmpty();
  }

  /** Whether a request that names no index finds something for these rules. */
  boolean available(ReadRules rules) {
    return table.dialect().vectors() && exists() && shown(indexes.get(0), rules);
  }

  boolean any(ReadRules rules) {
    return indexes.stream().anyMatch(index -> shown(index, rules));
  }

  private boolean shown(Index index, ReadRules rules) {
    return !index.column.writeOnly() && table.visible(index.column.path(), rules);
  }

  /** The indexes that read nothing the rules hide, as {@code /meta} tells them. */
  List<Map<String, Object>> meta(ReadRules rules) {
    return indexes.stream()
        .filter(index -> shown(index, rules))
        .map(
            index ->
                Map.<String, Object>of(
                    "name", index.name,
                    "description", index.description,
                    "type", "vector",
                    "isDefault", index == indexes.get(0)))
        .toList();
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  /** Whether the term of a request is to be compared by its meaning. */
  static boolean asked(Map<String, Object> controls) {
    return controls.get("$vector") instanceof String
        && controls.get("$search") instanceof String term
        && !term.isEmpty();
  }

  private Optional<Index> index(Map<String, Object> controls) {
    String name = (String) controls.get("$vector");
    return indexes.stream().filter(one -> name.isEmpty() || one.name.equals(name)).findFirst();
  }

  /**
   * Refuses an index that is not there, or is over a field the request may not see: what is near
   * would tell its meaning.
   */
  void check(Map<String, Object> controls, ReadRules rules, Supplier<Embedding> embedding) {
    if (!asked(controls)) {
      return;
    }
    if (embedding.get() == null) {
      throw unavailable();
    }
    if (index(controls).filter(index -> shown(index, rules)).isEmpty()) {
      String name = (String) controls.get("$vector");
      throw RequestException.invalidQuery(
          "$vector",
          name.isEmpty()
              ? "No vector index available"
              : "Vector index \"" + name + "\" not found");
    }
    if (!table.dialect().vectors()) {
      throw unavailable();
    }
  }

  private static RequestException unavailable() {
    return RequestException.unavailable(
        "$vector", "Vector search is not available here", "VECTOR_NOT_SUPPORTED");
  }

  /** The search of checked controls. */
  Ranking of(Map<String, Object> controls, Embedding embedding) {
    if (Boolean.FALSE.equals(controls.get("$rank"))) {
      throw RequestException.invalidQuery(
          "$rank",
          "vectorSearch results are similarity-ordered — $rank: false applies to text search only");
    }
    Double least = null;
    if (controls.get("$threshold") instanceof String text && !text.isEmpty()) {
      least = Numbers.ofJs(text);
      if (!Double.isFinite(least)) {
        throw RequestException.invalidQuery("$threshold", "$threshold must be a finite number");
      }
    }
    Index index = index(controls).orElseThrow();
    // (last: a model may be slow, and paid for)
    String name = (String) controls.get("$vector");
    double[] vector =
        embedding.of((String) controls.get("$search"), table, name.isEmpty() ? null : name);
    least = least == null ? index.least : least;
    StringBuilder text = new StringBuilder("[");
    for (double n : vector) {
      text.append(text.length() > 1 ? "," : "").append(JsValues.number(n));
    }
    return new Near(
        index, text.append(']').toString(), least == null ? null : index.metric.most(least));
  }
}
