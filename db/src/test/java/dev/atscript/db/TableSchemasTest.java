package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.networknt.schema.InputFormat;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** What a table says of its rows, against what the TypeScript server took and gave. */
class TableSchemasTest {
  private static final Path DIR = Path.of("../conformance/golden/tables");
  private static final AtGraph GRAPH =
      AtGraph.load(TableSchemasTest.class, "/tables/graph.json", "/tables/schemas.json");

  private static AtTable table(String type) {
    String[] name = type.split("#");
    return AtTable.of(GRAPH.type(name[0], name[1]));
  }

  private static TableSchemas of(String type) {
    return TableSchemas.of(table(type));
  }

  private static Schema validator(TableSchemas table, Map<String, Object> schema) {
    return SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7)
        .getSchema(AtJson.write(Map.of("allOf", List.of(schema), "$defs", table.definitions())));
  }

  private static Map<String, Object> read(String file) throws Exception {
    return Values.object(AtJson.parse(Files.readString(DIR.resolve(file))));
  }

  @Test
  void takesTheWritesTheServerTook() throws Exception {
    List<String> wrong = new ArrayList<>();
    int taken = 0;
    int refused = 0;
    for (var entry : Values.object(read("writes.json").get("tables")).entrySet()) {
      TableSchemas table = of(entry.getKey());
      WriteLayout writes = table(entry.getKey()).writes();
      Schema input = validator(table, table.input());
      Schema patch = validator(table, table.patch());
      for (Object raw : (List<?>) Values.object(entry.getValue()).get("answers")) {
        List<?> answer = (List<?>) raw;
        String method = (String) answer.get(0);
        if (method.equals("DELETE")) {
          continue;
        }
        boolean good = ((Number) answer.get(4)).intValue() < 300;
        Object sent = answer.get(2);
        for (Object row : sent instanceof List<?> rows ? rows : List.of(sent == null ? "" : sent)) {
          String json = AtJson.write(row);
          if (json.contains("e+")) {
            // (whole numbers this validator cannot read)
            continue;
          }
          var errors = (method.equals("PATCH") ? patch : input).validate(json, InputFormat.JSON);
          if (!method.equals("POST")) {
            // (what the server does not look at, as it sets or keeps it)
            errors =
                errors.stream()
                    .filter(
                        error -> {
                          var at = error.getInstanceLocation();
                          String field =
                              at.getNameCount() == 0 ? error.getProperty() : at.getName(0);
                          return field == null || !writes.now.contains(field) && !writes.insertOnly.contains(field);
                        })
                    .toList();
          }
          if (good) {
            taken++;
            if (!errors.isEmpty()) {
              wrong.add(entry.getKey() + " " + method + " " + json + "\n  " + errors);
            }
          } else if (!errors.isEmpty()) {
            refused++;
          }
        }
      }
    }
    System.out.println(taken + " rows taken, " + refused + " refused, " + wrong.size() + " wrong");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(wrong.size(), 15))));
    assertTrue(taken > 2000 && refused > 1000, taken + " " + refused);
  }

  /** (the rows of the recording hold any values: only the names of the fields are compared) */
  @Test
  void namesTheFieldsOfRows() throws Exception {
    Map<String, Object> reads = read("reads.json");
    List<?> bodies = (List<?>) reads.get("bodies");
    List<String> wrong = new ArrayList<>();
    int compared = 0;
    for (var entry : Values.object(reads.get("tables")).entrySet()) {
      TableSchemas table = of(entry.getKey());
      Set<String> objects = table(entry.getKey()).objects().keySet();
      Map<String, Object> row = table.row();
      Map<String, Object> definitions = table.definitions();
      for (Object raw : (List<?>) Values.object(entry.getValue()).get("answers")) {
        List<?> answer = (List<?>) raw;
        String request = (String) answer.get(0);
        if (((Number) answer.get(2)).intValue() == 200
            && request.startsWith("query")
            && AtJson.parse((String) bodies.get(((Number) answer.get(4)).intValue()))
                instanceof List<?> rows) {
          for (Object one : rows) {
            compared++;
            unknown(one, row, definitions, objects, "")
                .forEach(path -> wrong.add(entry.getKey() + " " + path + " of " + request));
          }
        }
      }
    }
    System.out.println(compared + " rows, " + wrong.size() + " wrong");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(wrong.size(), 15))));
    assertTrue(compared > 2000, "" + compared);
  }

  private static List<String> unknown(
      Object value, Object raw, Map<String, Object> definitions, Set<String> objects, String path) {
    if (!(raw instanceof Map<?, ?> schema)) {
      return List.of();
    }
    if (schema.get("$ref") instanceof String ref) {
      return unknown(value, definitions.get(ref.substring("#/$defs/".length())), definitions, objects, path);
    }
    if (schema.get("anyOf") instanceof List<?> branches
        && Map.of("type", "null").equals(branches.get(1))) {
      return unknown(value, branches.get(0), definitions, objects, path);
    }
    List<String> out = new ArrayList<>();
    if (value instanceof Map<?, ?> object
        && schema.get("properties") instanceof Map<?, ?> fields) {
      object.forEach(
          (name, inside) -> {
            if (!((String) name).startsWith("$") && !fields.containsKey(name)) {
              out.add(path + name);
            }
            // (what is kept as JSON may be anything here)
            if (objects.contains(path + name)) {
              out.addAll(unknown(inside, fields.get(name), definitions, objects, path + name + "."));
            }
          });
    }
    return out;
  }

  @Test
  void leavesTheModelsAsTheyAre() {
    TableSchemas orders = of("orders.as#Task");
    String before = AtJson.write(orders.models().definitions());
    orders.row();
    orders.input();
    orders.patch();
    assertEquals(before, AtJson.write(orders.models().definitions()));
  }
}
