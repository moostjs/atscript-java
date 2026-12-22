package dev.atscript.query;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.atscript.AtJson;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Hostile input, and where this module means to differ from the TypeScript one. */
class QueryLimitsTest {
  private static final int LONG = 200_000;

  /** Runs on the small stack a server thread may have. */
  private static void onSmallStack(Runnable body) {
    AtomicReference<Throwable> failure = new AtomicReference<>();
    Thread thread = new Thread(null, body, "small", 512 * 1024);
    thread.setUncaughtExceptionHandler((t, e) -> failure.set(e));
    assertTimeoutPreemptively(
        Duration.ofSeconds(10),
        () -> {
          thread.start();
          thread.join();
        });
    assertDoesNotThrow(
        () -> {
          if (failure.get() != null) {
            throw failure.get();
          }
        });
  }

  private static String outcome(String query) {
    try {
      QueryUrl.parseUrl(query);
      return "ok";
    } catch (QuerySyntaxException e) {
      return e.getMessage();
    }
  }

  private static String nested(String open, String inside, String close, int depth) {
    return open.repeat(depth) + inside + close.repeat(depth);
  }

  @Test
  void nestingIsLimited() {
    onSmallStack(
        () -> {
          assertEquals("ok", outcome(nested("(", "a=1", ")", 100)));
          assertEquals("ok", outcome(nested("!(", "a=1", ")", 100)));
          assertEquals(
              "Groups nested deeper than 100 levels at pos 100",
              outcome(nested("(", "a=1", ")", 101)));
          assertEquals("ok", outcome(nested("r=$some(", "a=1", ")", 32)));
          assertTrue(
              outcome(nested("r=$some(", "a=1", ")", 33))
                  .startsWith("Relational predicates nested deeper than 32 levels"));
          assertEquals("ok", outcome(nested("$with=r(", "a=1", ")", 100)));
          assertEquals(
              "$with relations nested deeper than 100 levels",
              outcome(nested("$with=r(", "a=1", ")", 101)));
          // (all three at once, in one stack)
          String filter = nested("(", nested("r=$some(", "a=1", ")", 32), ")", 100);
          assertEquals("ok", outcome(nested("$with=r(", filter, ")", 100)));
        });
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "(", ")", "!(", "'", "\\'", "%27", "a(", "$with=a(", "$with=a,", "$select=a(", "a.", "+a",
        "/\\", "a=1&", "a=1^", "a=1&$with=b&", "$sort=a&", "a-", " ", "%20", "1", "$some(", "a=$some(",
        "$select=sum(-", "$select=count(*),", "$having=a=1&", "a{b,", "=", "%", "%5C", "0.", "$"
      })
  void longInputStaysLinear(String piece) {
    String repeated = piece.repeat(LONG / piece.length());
    onSmallStack(
        () -> {
          outcome(repeated);
          outcome("a='" + repeated);
          outcome("a=" + repeated + "'");
          outcome("a{" + repeated + "}");
          outcome("$select=sum(" + repeated + "):x");
          outcome("$select=" + repeated);
          outcome("$from=(" + repeated + ")");
          QueryUrl.splitUrlSegments(repeated);
        });
  }

  @Test
  void longExpressionsNeedNoStack() {
    onSmallStack(
        () -> {
          String sum = "a+".repeat(50_000) + "a";
          Map<String, Object> query =
              QueryUrl.parseUrl("$groupBy=g&$select=sum(" + sum + "):x,expr(" + sum + "):y");
          Map<String, Object> resolved =
              Aggregates.resolveBuckets(
                  Values.object(query.get("controls")), ResolveOptions.DEFAULT);
          assertEquals(false, resolved.get("ok"));
          assertTrue(
              AtJson.write(resolved).contains("Expression is nested too deeply")
                  || AtJson.write(resolved).contains("Expression is too large"));
        });
  }

  @Test
  void deepFiltersNeedNoStack() {
    Object filter = Map.of("a", 1);
    Object relation = Map.of("a", 1);
    for (int i = 0; i < 50_000; i++) {
      filter = Map.of("$not", filter);
      relation = Map.of("r", Map.of("$some", relation));
    }
    Map<String, Object> deep = Values.object(filter);
    assertEquals(1, Filters.walkFilter(deep, new FilterCounter()));
    assertEquals(Set.of("a"), Insights.compute(deep, null).keySet());
    assertEquals(null, Filters.shapeProblem(deep));
    // (too many relations inside each other are reported as unreadable)
    Set<String> fields = Insights.compute(relation, null).keySet();
    assertTrue(fields.stream().anyMatch(field -> field.endsWith(".$filter")));
    assertEquals(102, fields.size());
  }

  private static final class FilterCounter implements FilterVisitor<Integer> {
    @Override
    public Integer comparison(String field, String op, Object value) {
      return 1;
    }

    @Override
    public Integer and(List<Integer> children) {
      return children.size();
    }

    @Override
    public Integer or(List<Integer> children) {
      return children.size();
    }

    @Override
    public Integer not(Integer child) {
      return child;
    }
  }

  /** In TypeScript these names clash with what every object inherits. */
  @Test
  void namesOfJavaScriptObjectsAreOrdinaryFields() {
    Map<String, Object> query = QueryUrl.parseUrl("constructor>1&a=2&1<__proto__<3&$sort=__proto__");
    assertEquals(
        "{\"constructor\":{\"$gt\":1},\"a\":2,\"__proto__\":{\"$gt\":1,\"$lt\":3}}",
        AtJson.write(query.get("filter")));
    assertEquals("{\"$sort\":{\"__proto__\":1}}", AtJson.write(query.get("controls")));
    assertEquals(Set.of("$gt", "$lt", "$order"), Insights.of(query).get("__proto__"));
  }

  /** In TypeScript {@code -0} would write into the list. */
  @Test
  void exclusionsDoNotChangeAList() {
    Map<String, Object> query = QueryUrl.parseUrl("$select=a,b&$select=-0,-length,-4294967294");
    assertEquals("{\"$select\":[\"a\",\"b\"]}", AtJson.write(query.get("controls")));
  }

  @Test
  void insightsSentByAClientAreNotTrusted() {
    Object query = AtJson.parse("{\"filter\":{\"secret\":1},\"insights\":{\"name\":[\"$eq\"]}}");
    assertEquals(Set.of("secret"), Insights.of(Values.object(query)).keySet());
    Insights insights = Insights.of(QueryUrl.parseUrl("a=1"));
    assertThrows(UnsupportedOperationException.class, () -> insights.get("a").add("$ne"));
    assertThrows(UnsupportedOperationException.class, () -> insights.entrySet().clear());
  }

  @Test
  void immutableControlsCanBeRead() {
    Map<String, Object> relation = Map.of("name", "posts", "filter", Map.of("a", 1));
    Insights insights = Insights.compute(null, Map.of("$with", List.of(relation)));
    assertEquals(Set.of("posts", "posts.a"), insights.keySet());
    assertFalse(relation.containsKey("insights"));
  }
}
