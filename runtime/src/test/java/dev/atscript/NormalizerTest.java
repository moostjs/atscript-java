package dev.atscript;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.ValidatorOptions.Partial;
import dev.atscript.ValidatorOptions.UnknownProps;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * Every result of {@code conformance/normalize.ts}, reproduced. {@code -Dconformance.dirs=a,b} runs
 * other corpora it wrote too.
 */
class NormalizerTest {
  private static final Path GOLDEN = Path.of("../conformance/golden/normalize");

  @TestFactory
  Stream<DynamicTest> normalizes() throws IOException {
    List<Path> corpora = new ArrayList<>(List.of(GOLDEN));
    for (String root : System.getProperty("conformance.dirs", "").split(",")) {
      if (!root.isBlank()) {
        try (Stream<Path> children = Files.list(Path.of(root))) {
          children
              .filter(dir -> Files.exists(dir.resolve("normalize.json")))
              .sorted()
              .forEach(corpora::add);
        }
      }
    }
    return corpora.stream()
        .map(dir -> DynamicTest.dynamicTest(dir.getFileName().toString(), () -> normalizes(dir)));
  }

  private static void normalizes(Path dir) throws IOException {
    AtGraph graph = AtGraph.parse(Files.readString(dir.resolve("graph.json")));
    Map<?, ?> golden = (Map<?, ?>) AtJson.parse(Files.readString(dir.resolve("normalize.json")));
    List<String> mismatches = new ArrayList<>();
    int count = 0;
    for (Map.Entry<?, ?> file : golden.entrySet()) {
      for (Map.Entry<?, ?> entry : ((Map<?, ?>) file.getValue()).entrySet()) {
        AtNode type = graph.type((String) file.getKey(), (String) entry.getKey());
        Map<?, ?> expected = (Map<?, ?>) entry.getValue();
        assertEquals(expected.get("normalizers"), Normalizer.hasNormalizers(type), type.id());
        for (Object item : (List<?>) expected.get("cases")) {
          String mismatch = check(type, (Map<?, ?>) item);
          count++;
          if (mismatch != null) {
            mismatches.add(file.getKey() + "#" + entry.getKey() + "\n" + mismatch);
          }
        }
      }
    }
    System.out.println("normalize " + dir.getFileName() + ": " + count + " cases");
    assertTrue(
        mismatches.isEmpty(),
        () ->
            mismatches.size()
                + " mismatches\n"
                + String.join("\n", mismatches.subList(0, Math.min(5, mismatches.size()))));
  }

  private static String check(AtNode type, Map<?, ?> item) {
    Object value = item.get("value");
    String before = AtJson.write(value);
    Object out = Normalizer.normalize(type, value, options((Map<?, ?>) item.get("options")));
    // (no `out`: the same object)
    boolean same = !item.containsKey("out");
    String expected = same ? before : AtJson.write(item.get("out"));
    String got = AtJson.write(out);
    String problem =
        !expected.equals(got)
            ? "result"
            : same != (out == value)
                ? "same object: " + (out == value)
                : !same && ((Number) item.get("shared")).intValue() != sharing(out, value)
                    ? "shares " + sharing(out, value) + ", not " + item.get("shared")
                    : !before.equals(AtJson.write(value)) ? "input changed" : null;
    return problem == null
        ? null
        : "  " + problem + "\n  options  " + item.get("options") + "\n  value    " + before
            + "\n  expected " + expected + "\n  got      " + got;
  }

  private static ValidatorOptions options(Map<?, ?> raw) {
    if (raw == null) {
      return ValidatorOptions.DEFAULT;
    }
    Object partial = raw.get("partial");
    Object unknown = raw.get("unknownProps");
    return ValidatorOptions.DEFAULT
        .partial(
            partial == null ? Partial.NONE : partial.equals("deep") ? Partial.DEEP : Partial.TOP)
        .unknownProps(
            unknown == null
                ? UnknownProps.ERROR
                : unknown.equals("strip") ? UnknownProps.STRIP : UnknownProps.IGNORE);
  }

  /** How many of the input's own maps and lists the output holds. */
  private static int sharing(Object out, Object input) {
    Set<Object> own = Collections.newSetFromMap(new IdentityHashMap<>());
    collect(input, own);
    return count(out, own);
  }

  private static void collect(Object value, Set<Object> own) {
    if (value instanceof Map || value instanceof List) {
      own.add(value);
      children(value).forEach(child -> collect(child, own));
    }
  }

  private static int count(Object value, Set<Object> own) {
    if (!(value instanceof Map || value instanceof List)) {
      return 0;
    }
    return own.contains(value)
        ? 1
        : children(value).stream().mapToInt(child -> count(child, own)).sum();
  }

  private static Collection<?> children(Object value) {
    return value instanceof Map<?, ?> map ? map.values() : (List<?>) value;
  }

  // What JSON cannot carry

  private static AtNode type(String name) throws IOException {
    return AtGraph.parse(Files.readString(GOLDEN.resolve("graph.json"))).type("normalize.as", name);
  }

  @Test
  void takesImmutableValues() throws IOException {
    Map<String, Object> value = Map.of("a", " x ", "inner", Map.of("x", " "));
    Object out = Normalizer.normalize(type("Left"), value);
    assertEquals(Map.of("a", "x", "inner", Map.of("x", " ")), out);
    assertSame(value.get("inner"), ((Map<?, ?>) out).get("inner"));
    assertEquals(
        List.of(List.of("a")),
        Normalizer.normalize(type("TrimmedJson"), List.of(List.of(" a"))));
  }

  @Test
  void leavesOtherObjectsAndMissingValues() throws IOException {
    Instant now = Instant.now();
    for (Object value : new Object[] {now, Undefined.INSTANCE, null, 1, " x "}) {
      assertSame(value, Normalizer.normalize(type("Contact"), value));
    }
    Map<?, ?> out =
        (Map<?, ?>) Normalizer.normalize(type("Contact"), Map.of("name", " x ", "any", now));
    assertSame(now, out.get("any"));
  }

  @Test
  void judgesBranchesWithPartialIf() throws IOException {
    Object value = Map.of("a", "Abc");
    assertSame(value, Normalizer.normalize(type("Judged"), value));
    ValidatorOptions options = ValidatorOptions.DEFAULT.partialIf((type, path) -> true);
    assertEquals(Map.of("a", "abc"), Normalizer.normalize(type("Judged"), value, options));
  }

  @Test
  void recursiveUnionsTakeLinearTime() throws IOException {
    Object value = Map.of("b", " x ", "children", List.of());
    for (int i = 0; i < 150; i++) {
      value = Map.of("b", " x ", "children", List.of(value, Map.of("b", "y", "children", List.of())));
    }
    Object deep = value;
    AtNode tree = type("Forest");
    Object out =
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> Normalizer.normalize(tree, deep));
    assertNotSame(deep, out);
    assertFalse(AtJson.write(out).contains(" x "));
  }
}
