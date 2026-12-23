package dev.atscript.db;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Finds the rows of a table around a point, by its {@code @db.index.geo} indexes. */
final class GeoSearch {
  /** An index, and the field with the points. */
  record Index(String name, AtColumn column) {}

  /** A point as clients write it: longitude, then latitude. */
  record Point(double lng, double lat) {
    static final String SQL = "ST_SetSRID(ST_MakePoint(?, ?), 4326)::geography";

    List<Object> params() {
      return List.of(lng, lat);
    }
  }

  /**
   * The rows asked for: within some meters of a point, and not nearer than others.
   *
   * @param most null for any distance
   * @param least null for none
   * @param ties the primary key, so that a row is on one page only
   */
  record Near(AtColumn column, Point point, Double most, Double least, List<AtColumn> ties)
      implements Ranking {
    /** The database rounds a distance it tells, but not one it looks up: a millimeter is enough. */
    private static final double ROUNDED = 0.001;

    @Override
    public Sql select(String columns, Sql from) {
      String name = Sql.quote(column.name());
      Sql rows =
          new Sql("ST_Distance(" + name + ", " + Point.SQL + ") AS " + DISTANCE, point.params());
      rows = Sql.join(List.of(rows, from), "", "SELECT " + columns, "");
      if (most != null) {
        // (says nothing new, but the database can look it up in the index)
        rows = rows.and(within(name, point, most + ROUNDED));
      }
      List<Object> params = new ArrayList<>(rows.params());
      String text = " FROM (" + rows.text() + ") AS \"_g\" WHERE " + DISTANCE + " IS NOT NULL";
      if (most != null) {
        text += " AND " + DISTANCE + " <= ?";
        params.add(most);
      }
      if (least != null) {
        text += " AND " + DISTANCE + " >= ?";
        params.add(least);
      }
      return new Sql(text, params);
    }

    @Override
    public void tell(Map<String, Object> row, Object distance) {
      row.put("$distance", distance);
    }
  }

  private final AtTable table;
  private final List<Index> indexes = new ArrayList<>();

  GeoSearch(AtTable table, List<?> indexes) {
    this.table = table;
    for (Object raw : indexes) {
      Map<String, Object> index = Values.object(raw);
      this.indexes.add(
          new Index(
              (String) index.get("name"), table.columns().get((String) index.get("path"))));
    }
  }

  boolean indexed(AtColumn column) {
    return indexes.stream().anyMatch(index -> index.column == column);
  }

  /** Whether a request that names no index finds something for these rules. */
  boolean available(ReadRules rules) {
    return !indexes.isEmpty() && shown(indexes.get(0), rules);
  }

  /** Whether there is an index at all for these rules. */
  boolean any(ReadRules rules) {
    return indexes.stream().anyMatch(index -> shown(index, rules));
  }

  private boolean shown(Index index, ReadRules rules) {
    return !index.column.writeOnly() && table.visible(index.column.path(), rules);
  }

  /** The index of that name, or the first one for null; one over a hidden field is as good as none. */
  Index index(String name, ReadRules rules) {
    return indexes.stream()
        .filter(index -> name == null || index.name.equals(name))
        .findFirst()
        .filter(index -> shown(index, rules))
        .orElseThrow(
            () ->
                RequestException.badIndex(
                    name == null || indexes.isEmpty() ? "" : name,
                    name == null || indexes.isEmpty()
                        ? "Table \"" + table.name()
                            + "\" declares no @db.index.geo — geoSearch requires a geo index"
                        : "Geo index \"" + name + "\" not found on table \"" + table.name() + "\""));
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  /** The point {@code $center=4.9,52.4} names. */
  static Point center(Object raw) {
    List<?> parts =
        raw instanceof String text
            ? List.of(text.split(",", -1))
            : raw instanceof List<?> list ? list : List.of();
    if (parts.size() == 2) {
      Point point = new Point(Numbers.ofJs(parts.get(0)), Numbers.ofJs(parts.get(1)));
      if (Double.isFinite(point.lng) && Double.isFinite(point.lat)) {
        return point;
      }
    }
    throw RequestException.invalidQuery(
        "$center", "$center is required: $center=lng,lat (GeoJSON order)");
  }

  /** The meters a control gives, or null. */
  static Double meters(Map<String, Object> controls, String name) {
    if (!controls.containsKey(name)) {
      return null;
    }
    double meters = Numbers.ofJs(controls.get(name));
    if (!Double.isFinite(meters) || meters < 0) {
      throw RequestException.invalidQuery(name, name + " must be a non-negative number of meters");
    }
    controls.put(name, Numbers.number(meters));
    return meters;
  }

  static void check(Point point, String path) {
    if (!(Math.abs(point.lng) <= 180 && Math.abs(point.lat) <= 90)) {
      throw RequestException.invalidQuery(
          path,
          "Invalid geo point at \"" + path
              + "\" — expected [lng, lat] with lng ∈ [-180, 180], lat ∈ [-90, 90]");
    }
  }

  // ── Conditions ────────────────────────────────────────────────────────────

  /** Refuses what is no {@code {center: [lng, lat], radius: meters}}. */
  static void checkCircle(String path, Object operand) {
    if (!(operand instanceof Map<?, ?> circle)) {
      throw RequestException.invalidQuery(
          path, "$geoWithin expects { center: [lng, lat], radius: meters }");
    }
    check(
        circle.get("center") instanceof List<?> center
                && center.size() == 2
                && center.stream().allMatch(Number.class::isInstance)
            ? point(center)
            : new Point(Double.NaN, Double.NaN),
        path + ".$geoWithin.center");
    if (!(circle.get("radius") instanceof Number radius
        && Double.isFinite(radius.doubleValue())
        && radius.doubleValue() > 0)) {
      throw RequestException.invalidQuery(
          path, "$geoWithin radius must be a positive number of meters");
    }
  }

  private static Point point(List<?> center) {
    return new Point(
        ((Number) center.get(0)).doubleValue(), ((Number) center.get(1)).doubleValue());
  }

  /** The condition that a point is in a checked circle. */
  static Sql within(String name, Object operand) {
    Map<String, Object> circle = Values.object(operand);
    return within(
        name,
        point((List<?>) circle.get("center")),
        ((Number) circle.get("radius")).doubleValue());
  }

  private static Sql within(String name, Point point, double meters) {
    List<Object> params = new ArrayList<>(point.params());
    params.add(meters);
    return new Sql("ST_DWithin(" + name + ", " + Point.SQL + ", ?)", params);
  }
}
