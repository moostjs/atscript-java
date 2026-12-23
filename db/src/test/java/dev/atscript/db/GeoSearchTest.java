package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** What rules do to a search around a point, and conditions of the application on points. */
class GeoSearchTest {
  private static AtTable places() throws Exception {
    Path graph = Path.of("../conformance/golden/tables/graph.json");
    return AtTable.of(AtGraph.parse(Files.readString(graph)).type("places.as", "Place"));
  }

  private static ReadRules rules(String hidden, Map<String, Object> scope) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return !path.equals(hidden);
      }

      @Override
      public Map<String, Object> scope() {
        return scope;
      }
    };
  }

  private static Map<String, Object> refused(TableReader reader, String query, ReadRules rules) {
    return assertThrows(
            RequestException.class, () -> reader.geo(query, rules, ActionRules.ALL), query)
        .body();
  }

  /** The distance to a hidden point would tell where it is. */
  @Test
  void hidesIndexes() throws Exception {
    AtTable table = places();
    TotalsReaderTest.Recorder recorder = new TotalsReaderTest.Recorder();
    TableReader reader = new TableReader(table, recorder);
    ReadRules noSpot = rules("at", null);
    String first = AtJson.write(refused(reader, "$center=1,2", noSpot));
    assertTrue(first.contains("declares no @db.index.geo"), first);
    String missing = AtJson.write(refused(reader, "$center=1,2&$index=nope", ReadRules.ALL));
    assertEquals(
        missing.replace("nope", "spot"),
        AtJson.write(refused(reader, "$center=1,2&$index=spot", noSpot)));
    assertEquals(null, recorder.sent);
    assertEquals(List.of(), reader.geo("$center=1,2&$index=gate", noSpot, ActionRules.ALL));

    Map<String, Object> meta = TableMeta.of(table, "/places", noSpot);
    assertEquals(false, meta.get("geoSearchable"));
    assertTrue(Values.object(meta.get("crud")).containsKey("geo"));
    assertFalse(AtJson.write(meta).contains("\"at\""));
  }

  @Test
  void keepsToTheScope() throws Exception {
    TotalsReaderTest.Recorder recorder = new TotalsReaderTest.Recorder();
    TableReader reader = new TableReader(places(), recorder);
    ReadRules near = rules(null, Map.of("gate", circle(List.of(4.9, 52.4), 500)));
    reader.query("name=x", near, ActionRules.ALL);
    assertTrue(
        recorder.sent.text().contains(
            "WHERE \"name\" = ? AND ST_DWithin(\"gate\", ST_SetSRID(ST_MakePoint(?, ?),"
                + " 4326)::geography, ?)"),
        recorder.sent.text());
    assertEquals(List.of("x", 4.9, 52.4, 500.0, 1000L), recorder.sent.params());
    reader.geo("$center=1,2&$maxDistance=10", near, ActionRules.ALL);
    assertEquals(
        List.of(1.0, 2.0, 4.9, 52.4, 500.0, 1.0, 2.0, 10.001, 10.0, 1000L),
        recorder.sent.params());
    assertTrue(
        recorder.sent.text().endsWith(" ORDER BY \"__atscript_distance\" ASC, \"id\" ASC LIMIT ?"),
        recorder.sent.text());
  }

  private static Map<String, Object> circle(Object center, Object radius) {
    return Map.of("$geoWithin", Map.of("center", center, "radius", radius));
  }

  @Test
  void refusesWhatIsNoCircle() throws Exception {
    TableReader reader = new TableReader(places(), new TotalsReaderTest.Recorder());
    Map<Map<String, Object>, String> wrong =
        Map.of(
            Map.of("name", circle(List.of(1, 2), 5)), "requires a db.geoPoint field",
            Map.of("at", Map.of("$geoWithin", 5)), "expects { center: [lng, lat], radius: meters }",
            Map.of("at", circle(List.of(1), 5)), "Invalid geo point at \"at.$geoWithin.center\"",
            Map.of("at", circle(List.of(181, 2), 5)), "Invalid geo point",
            Map.of("at", circle(List.of("1", 2), 5)), "Invalid geo point",
            Map.of("at", circle(List.of(1, 2), 0)), "radius must be a positive number of meters");
    wrong.forEach(
        (scope, message) -> {
          String told =
              assertThrows(
                      RequestException.class,
                      () -> reader.query("", rules(null, scope), ActionRules.ALL))
                  .getMessage();
          assertTrue(told.contains(message), told);
        });
  }
}
