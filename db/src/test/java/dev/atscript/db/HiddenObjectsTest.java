package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.atscript.AtGraph;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Whether an object is there tells nothing of a value in it that the request may not see. */
class HiddenObjectsTest {
  /** {@code place} may be missing, and has a {@code city} and a write-only {@code code}. */
  private static List<Map<String, Object>> places(ReadRules rules, Object... stored)
      throws Exception {
    AtGraph graph = AtGraph.parse(Files.readString(SqliteTables.DIR.resolve("graph.json")));
    List<Map<String, Object>> rows = new ArrayList<>();
    for (Object place : stored) {
      Map<String, Object> row = new LinkedHashMap<>(Map.of("id", 1));
      row.put("place", place);
      rows.add(row);
    }
    AtTable.of(graph.type("orders.as", "Task")).hiddenObjects().leaveOut(rows, rules);
    return rows;
  }

  private static Map<String, Object> place(Object... fields) {
    Map<String, Object> out = new HashMap<>();
    for (int i = 0; i < fields.length; i += 2) {
      out.put((String) fields[i], fields[i + 1]);
    }
    return out;
  }

  @Test
  void anEmptyObjectAndNoneAreTheSame() throws Exception {
    Map<String, Object> none = Map.of("id", 1);
    assertEquals(
        Arrays.asList(none, none, Map.of("id", 1, "place", Map.of("city", "c"))),
        places(ReadRules.ALL, place(), null, place("city", "c")));
  }

  /** (what is shown of it is shown, null too) */
  @Test
  void anObjectWithAVisibleFieldStays() throws Exception {
    assertEquals(
        List.of(Map.of("id", 1, "place", place("city", null))),
        places(ReadRules.ALL, place("city", null)));
  }
}
