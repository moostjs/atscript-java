package dev.atscript;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.ValidatorOptions.Partial;
import dev.atscript.ValidatorOptions.UnknownProps;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Every result in the golden corpus, reproduced. {@code -Dconformance.dirs=a,b} runs other corpora
 * written by {@code conformance/export.ts} too.
 */
class ConformanceTest {
  private static Stream<Path> corpora() throws IOException {
    List<Path> out = new ArrayList<>();
    String dirs = System.getProperty("conformance.dirs", "");
    for (String root : ("../conformance/golden," + dirs).split(",")) {
      if (!root.isBlank()) {
        try (Stream<Path> children = Files.list(Path.of(root))) {
          children.filter(dir -> Files.exists(dir.resolve("validate.json"))).sorted().forEach(out::add);
        }
      }
    }
    assertFalse(out.isEmpty(), "no corpus: run node conformance/export.ts");
    return out.stream();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> read(Path file) throws IOException {
    return (Map<String, Object>) AtJson.parse(Files.readString(file));
  }

  @Test
  void refusesModelsOfANewerGenerator() {
    IllegalArgumentException refused =
        assertThrows(IllegalArgumentException.class, () -> AtGraph.parse("{\"$graph\":3}"));
    assertTrue(refused.getMessage().contains("Raise both"), refused::getMessage);
  }

  @TestFactory
  Stream<DynamicTest> serializes() throws IOException {
    return corpora()
        .map(dir -> DynamicTest.dynamicTest(dir.getFileName().toString(), () -> serializes(dir)));
  }

  private static void serializes(Path dir) throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    Map<String, Object> golden = read(dir.resolve("serialize.json"));
    List<?> depths = (List<?>) golden.get("refDepths");
    ((Map<?, ?>) golden.get("types"))
        .forEach(
            (file, types) ->
                ((Map<?, ?>) types)
                    .forEach(
                        (name, payloads) -> {
                          AtNode type = graph.type((String) file, (String) name);
                          for (int i = 0; i < depths.size(); i++) {
                            double depth = ((Number) depths.get(i)).doubleValue();
                            assertEquals(
                                ((List<?>) payloads).get(i),
                                AtSerializer.toJson(type, SerializeOptions.DEFAULT.refDepth(depth)),
                                file + "#" + name + " at refDepth " + depth);
                          }
                        }));
  }

  @TestFactory
  Stream<DynamicTest> describes() throws IOException {
    return corpora()
        .filter(dir -> Files.exists(dir.resolve("json-schema.json")))
        .flatMap(
            dir ->
                Stream.of("json-schema.json", "tool-schema.json")
                    .map(
                        file ->
                            DynamicTest.dynamicTest(
                                dir.getFileName() + " " + file, () -> describes(dir, file))));
  }

  private static String text(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void describes(Path dir, String golden) throws IOException {
    AtGraph graph =
        AtGraph.parse(Files.readString(dir.resolve("graph.json")))
            .with(
                () -> text(dir.resolve("schemas.json")), () -> text(dir.resolve("tool-schemas.json")));
    List<String> wrong = new ArrayList<>();
    int count = 0;
    for (Map.Entry<String, Object> file : read(dir.resolve(golden)).entrySet()) {
      for (Map.Entry<?, ?> type : ((Map<?, ?>) file.getValue()).entrySet()) {
        AtNode node = graph.type(file.getKey(), (String) type.getKey());
        Map<String, Object> made =
            golden.startsWith("tool") ? node.toolSchema() : node.jsonSchema();
        SameSchema same = new SameSchema((Map<?, ?>) type.getValue(), made);
        count++;
        if (same.difference() != null) {
          wrong.add(file.getKey() + "#" + type.getKey() + same.difference());
        }
      }
    }
    System.out.println(count + " schemas, " + wrong.size() + " differences");
    assertEquals("", String.join("\n", wrong.subList(0, Math.min(5, wrong.size()))));
  }

  @TestFactory
  Stream<DynamicTest> validates() throws IOException {
    return corpora()
        .map(dir -> DynamicTest.dynamicTest(dir.getFileName().toString(), () -> validates(dir)));
  }

  private static void validates(Path dir) throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    List<Runnable> failures = new ArrayList<>();
    int count = 0;
    for (Map.Entry<String, Object> file : read(dir.resolve("validate.json")).entrySet()) {
      for (Map.Entry<?, ?> type : ((Map<?, ?>) file.getValue()).entrySet()) {
        AtNode node = graph.type(file.getKey(), (String) type.getKey());
        int i = 0;
        for (Object item : (List<?>) type.getValue()) {
          String at = file.getKey() + "#" + type.getKey() + " case " + i++;
          String mismatch = check(node, (Map<?, ?>) item, at);
          count++;
          if (mismatch != null && failures.size() < 5) {
            failures.add(() -> assertEquals("", mismatch));
          }
        }
      }
    }
    assertTrue(count > 0 || graph.files().values().stream().allMatch(Map::isEmpty));
    assertAll(failures.stream().map(f -> f::run));
  }

  private static String check(AtNode node, Map<?, ?> item, String at) {
    ValidatorOptions options = options((Map<?, ?>) item.get("options"));
    Object value = item.get("value");
    String json = AtJson.write(value);
    Object untouched = AtJson.parse(json);
    Validator only = node.validator(options.checkOnly());
    String checked = item.containsKey("checked") ? AtJson.write(item.get("checked")) : null;
    for (String one :
        List.of(errors(new Walk(only, null).run(untouched)), errors(only.validate(untouched)))) {
      String wanted =
          checked != null ? checked : item.containsKey("errors") ? AtJson.write(item.get("errors")) : "[]";
      if (!wanted.equals(one) || !AtJson.write(untouched).equals(AtJson.write(AtJson.parse(json)))) {
        return at + " (check only)\n  value    " + json + "\n  expected " + wanted
            + "\n  got      " + one + "\n  after    " + AtJson.write(untouched);
      }
    }
    // (the walk alone, then as callers get it: the quick check must agree with it)
    Object copy = AtJson.parse(json);
    String walked = errors(new Walk(node.validator(options), null).run(copy));
    String got = errors(node.validator(options).validate(value));
    String expected = item.containsKey("errors") ? AtJson.write(item.get("errors")) : "[]";
    String after = AtJson.write(item.containsKey("after") ? item.get("after") : AtJson.parse(json));
    if (!expected.equals(walked) || !after.equals(AtJson.write(copy))) {
      return at + "\n  value    " + json + "\n  expected " + expected + "\n  got      " + walked
          + "\n  after    " + AtJson.write(copy);
    }
    if (!expected.equals(got) || !after.equals(AtJson.write(value))) {
      return at + " (quick check)\n  value    " + json + "\n  expected " + expected
          + "\n  got      " + got + "\n  after    " + AtJson.write(value);
    }
    return null;
  }

  private static String errors(List<ValidationError> errors) {
    return AtJson.write(new ArrayList<Object>(errors.stream().map(ValidationError::toMap).toList()));
  }

  private static ValidatorOptions options(Map<?, ?> raw) {
    ValidatorOptions out = ValidatorOptions.DEFAULT;
    for (Map.Entry<?, ?> option : (raw == null ? new LinkedHashMap<>() : raw).entrySet()) {
      Object value = option.getValue();
      out =
          switch ((String) option.getKey()) {
            case "partial" -> out.partial("deep".equals(value) ? Partial.DEEP : Partial.TOP);
            case "unknownProps" ->
                out.unknownProps(UnknownProps.valueOf(((String) value).toUpperCase()));
            case "errorLimit" -> out.errorLimit(((Number) value).intValue());
            default -> throw new IllegalArgumentException("option " + option.getKey());
          };
    }
    return out;
  }
}
