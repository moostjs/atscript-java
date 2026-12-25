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
  enum Metric {
    COSINE,
    EUCLIDEAN,
    /** (databases give the negative one, so that less is nearer) */
    DOT_PRODUCT;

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

  /**
   * An index over the numbers of a field.
   *
   * @param least the score rows need, or null
   * @param key its name in MongoDB, or null
   * @param filters the fields whose conditions MongoDB looks at in the index
   */
  record Index(
      String name,
      String description,
      AtColumn column,
      Metric metric,
      Double least,
      String key,
      List<AtColumn> filters) {}

  /**
   * The rows nearest to {@code vector}.
   *
   * @param least the score they need, or null
   * @param ties what orders rows that are equally near
   */
  record Near(AtTable table, Index index, double[] vector, Double least, List<AtColumn> ties)
      implements Ranking {
    @Override
    public Sql select(String columns, Sql from) {
      StringBuilder numbers = new StringBuilder("[");
      for (double n : vector) {
        numbers.append(numbers.length() > 1 ? "," : "").append(JsValues.number(n));
      }
      Double most = least == null ? null : index.metric.most(least);
      List<Object> params = new ArrayList<>();
      params.add(numbers.append(']').toString());
      params.addAll(from.params());
      String text =
          " FROM (SELECT " + columns + "("
              + table.dialect().apart(Sql.quote(index.column.name()), index.metric, vector.length)
              + ") AS " + DISTANCE + from.text()
              + ") AS \"_v\" WHERE " + DISTANCE + " IS NOT NULL";
      if (most != null) {
        text += " AND " + DISTANCE + " <= ?";
        params.add(most);
      }
      return new Sql(text, params);
    }

    @Override
    public void tell(Map<String, Object> row, Object distance) {
      score(row, distance instanceof Number n ? index.metric.score(n.doubleValue()) : Double.NaN);
    }

    /** Tells a client the score of its row. */
    void score(Map<String, Object> row, double score) {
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
              index.get("threshold") instanceof Number n ? n.doubleValue() : null,
              (String) index.get("key"),
              ((List<?>) index.getOrDefault("filters", List.of()))
                  .stream().map(path -> table.columns().get((String) path)).toList()));
    }
  }

  // ── What clients are told ─────────────────────────────────────────────────

  boolean exists() {
    return !indexes.isEmpty();
  }

  /** Whether a request that names no index finds something for these rules. */
  boolean available(ReadRules rules) {
    return exists() && shown(indexes.get(0), rules);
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
  void check(
      Map<String, Object> controls, ReadRules rules, Supplier<Embedding> embedding,
      Database database) {
    if (!asked(controls)) {
      return;
    }
    // (who may not see everything reads the same of a hidden index as of none)
    if (rules == ReadRules.ALL && table.writeOnly().isEmpty() && embedding.get() == null) {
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
    if (embedding.get() == null || !table.dialect().vectors(database)) {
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
    if (index.column.type().meta("db.search.vector") instanceof Map<?, ?> says
        && says.get("dimensions") instanceof Number size
        && vector.length != size.intValue()) {
      throw RequestException.invalidQuery(
          "$vector",
          "The vector index \"" + index.name + "\" takes " + size + " numbers, got " + vector.length);
    }
    return new Near(
        table,
        index,
        vector,
        least == null ? index.least : least,
        table.dialect().keepsTies() ? List.of() : table.columns(table.primaryKey()));
  }
}
