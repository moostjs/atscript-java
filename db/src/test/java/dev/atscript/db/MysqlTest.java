package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import dev.atscript.AtGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** What the answers compared by {@code conformance/live.ts}, which runs this, do not show. */
@EnabledIfSystemProperty(named = "database.url", matches = "jdbc:(mysql|mariadb):.*")
class MysqlTest {
  private static HikariDataSource source;
  private static Database database;
  private static AtGraph graph;

  @BeforeAll
  static void open() throws Exception {
    graph = AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    source = source("");
    database = new JdbcDatabase(source, null, TableReaderTest.CIPHER);
  }

  @AfterAll
  static void close() {
    source.close();
  }

  private static HikariDataSource source(String settings) {
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl(System.getProperty("database.url").replace("{part}", "0") + settings);
    return new HikariDataSource(config);
  }

  private static AtTable table(String name) {
    String[] parts = name.split("#");
    return AtTable.of(graph.type(parts[0], parts[1]));
  }

  private static class Undo extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  /** The database stays as it was. */
  private static void undone(Runnable work) {
    assertThrows(
        Undo.class,
        () ->
            database.transaction(
                () -> {
                  work.run();
                  throw new Undo();
                }));
  }

  private static Map<String, Object> author(Object id, String name) {
    Map<String, Object> out = new LinkedHashMap<>(Map.of("name", name));
    if (id != null) {
      out.put("id", id);
    }
    return out;
  }

  private static Map<String, Object> client(String code) {
    return new LinkedHashMap<>(Map.of("code", code, "name", code));
  }

  private static Map<String, Object> insert(AtTable table, Object rows, String query) {
    return new TableWriter(table, database).insert(rows, query, ReadRules.ALL, WriteRules.ALL);
  }

  /** The database tells one number for a statement: some rows have their own ids, zero is none. */
  @Test
  void givesEachRowItsId() {
    AtTable table = table("library.as#Author");
    undone(
        () -> {
          List<Map<String, Object>> rows =
              new ArrayList<>(
                  List.of(
                      author(null, "a"), author(null, "b"), author(390_000_001, "c"),
                      author(0, "d"), author(null, "e"), author(390_000_002, "f")));
          List<?> ids = (List<?>) insert(table, rows, null).get("insertedIds");
          assertEquals(6, ids.size());
          for (int i = 0; i < 6; i++) {
            Map<String, Object> row =
                new TableReader(table, database).one(ids.get(i).toString(), null, ReadRules.ALL);
            assertEquals("abcdef".substring(i, i + 1), row.get("name"));
          }
        });
  }

  /** A total may have the name of a column. */
  @Test
  void placesTotalsWithoutAValue() {
    AtTable table = table("sales.as#Sale");
    undone(
        () -> {
          for (Object[] one : new Object[][] {{"t1", null}, {"t1", null}, {"t2", null}, {"t2", 2}, {"t3", 1}}) {
            Map<String, Object> row =
                new LinkedHashMap<>(
                    Map.of(
                        "region", one[0], "currency", "EUR", "soldAt", 0, "amount", "1", "quantity", 1,
                        "points", "1", "details", Map.of("kind", "k")));
            if (one[1] != null) {
              row.put("weight", one[1]);
            }
            insert(table, row, null);
          }
          for (String name : List.of("weight", "most")) {
            assertEquals(
                List.of("t3", "t2", "t1"),
                ((List<?>)
                        new TableReader(table, database)
                            .query(
                                "region{t1,t2,t3}&$groupBy=region&$select=region,max(weight):" + name
                                    + "&$sort=" + name + ":last",
                                ReadRules.ALL))
                    .stream().map(row -> ((Map<?, ?>) row).get("region")).toList());
          }
        });
  }

  /** Some are there, some twice in the request, some the same but for the case. */
  @Test
  void leavesOutTheRowsThatAreThere() {
    AtTable table = table("nested.as#Client");
    undone(
        () -> {
          insert(table, client("OLD1"), null);
          insert(table, client("ÉTÉ"), null);
          List<Map<String, Object>> rows = new ArrayList<>();
          for (String code : List.of("N1", "OLD1", "N2", "N1", "ETE", "N3", "N4")) {
            rows.add(client(code));
          }
          Map<String, Object> out = insert(table, rows, "$onConflict=ignore");
          assertEquals("[1, 3, 4]", out.get("conflicts").toString());
          assertEquals(4, ((List<?>) out.get("insertedIds")).size());
        });
  }

  /** The list is read before it is written: nobody may write in between. */
  @Test
  void keepsWhatOthersAddToAList() throws Exception {
    AtTable table = table("orders.as#Task");
    TableWriter writer = new TableWriter(table, database);
    Map<String, Object> before = new TableReader(table, database).one("1", null, ReadRules.ALL);
    ExecutorService threads = Executors.newFixedThreadPool(6);
    List<Future<?>> all = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      String label = "label " + i;
      all.add(
          threads.submit(
              () ->
                  writer.update(
                      new LinkedHashMap<>(
                          Map.of(
                              "id", 1, "labels",
                              new LinkedHashMap<>(Map.of("$insert", List.of(label))))),
                      ReadRules.ALL,
                      WriteRules.ALL)));
    }
    for (Future<?> each : all) {
      each.get();
    }
    threads.shutdown();
    Object after = new TableReader(table, database).one("1", null, ReadRules.ALL).get("labels");
    Object had = before.get("labels");
    int size = had == null ? 0 : ((List<?>) had).size();
    assertEquals(size + 60, ((List<?>) after).size());
    Map<String, Object> back = new LinkedHashMap<>();
    back.put("id", 1);
    back.put("labels", had);
    writer.update(back, ReadRules.ALL, WriteRules.ALL);
  }

  /**
   * The server takes back the whole transaction of the one it picks, and would store what that one does
   * next.
   */
  @Test
  void aDeadlockEndsTheTransactionThatCatchesIt() throws Exception {
    AtTable table = table("library.as#Author");
    TableWriter writer = new TableWriter(table, database);
    TableReader reader = new TableReader(table, database);
    List<Integer> ids = List.of(390_000_011, 390_000_012);
    ids.forEach(id -> insert(table, author(id, "before"), null));
    CyclicBarrier both = new CyclicBarrier(2);
    AtomicInteger caught = new AtomicInteger();
    ExecutorService threads = Executors.newFixedThreadPool(2);
    try {
      List<Future<?>> all = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
        int mine = ids.get(i);
        int other = ids.get(1 - i);
        all.add(
            threads.submit(
                () ->
                    database.transaction(
                        () -> {
                          writer.update(author(mine, "by " + mine), ReadRules.ALL, WriteRules.ALL);
                          await(both);
                          try {
                            writer.update(author(other, "by " + mine), ReadRules.ALL, WriteRules.ALL);
                          } catch (RequestException e) {
                            caught.incrementAndGet();
                            assertThrows(
                                RequestException.class,
                                () -> insert(table, author(mine + 10, "after"), null));
                          }
                          return null;
                        })));
      }
      List<Object> refused = new ArrayList<>();
      for (Future<?> each : all) {
        try {
          each.get();
        } catch (ExecutionException e) {
          refused.add(((RequestException) e.getCause()).body().get("code"));
        }
      }
      assertEquals(1, caught.get());
      assertEquals(List.of("DEADLOCK"), refused);
      Object won = reader.one(ids.get(0).toString(), null, ReadRules.ALL).get("name");
      assertEquals(won, reader.one(ids.get(1).toString(), null, ReadRules.ALL).get("name"));
      for (int id : ids) {
        assertEquals(List.of(), reader.query("id=" + (id + 10), ReadRules.ALL));
      }
    } finally {
      threads.shutdown();
      for (int id : ids) {
        writer.remove(String.valueOf(id), ReadRules.ALL, WriteRules.ALL);
      }
    }
  }

  private static void await(CyclicBarrier both) {
    try {
      both.await(20, TimeUnit.SECONDS);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** A statement may not read the table it writes to: rules may ask it to. */
  @Test
  void writesWhereRulesAskForRowsOfTheSameTable() {
    AtTable table = table("library.as#Author");
    ReadRules rules =
        new ReadRules() {
          @Override
          public Map<String, Object> scope() {
            return Map.of("mentor", Map.of("$some", Map.of("name", "old")));
          }
        };
    undone(
        () -> {
          insert(table, author(390_000_001, "old"), null);
          Map<String, Object> young = author(390_000_002, "young");
          young.put("mentorId", 390_000_001);
          insert(table, young, null);
          TableWriter writer = new TableWriter(table, database);
          for (int id : new int[] {390_000_001, 390_000_002}) {
            Object out = writer.update(author(id, "new " + id), rules, WriteRules.ALL);
            int wanted = id - 390_000_001;
            assertTrue(out.toString().contains("matchedCount=" + wanted), out.toString());
          }
          writer.update(author(390_000_001, "old"), ReadRules.ALL, WriteRules.ALL);
          assertEquals(
              "{deletedCount=1}", writer.remove("390000002", rules, WriteRules.ALL).toString());
        });
  }

  /** It would store other values than it is given. (The driver asks for a strict mode by itself.) */
  @Test
  void refusesAServerThatIsNotStrict() {
    try (HikariDataSource loose = source("&jdbcCompliantTruncation=false&sessionVariables=sql_mode=''")) {
      IllegalStateException refused =
          assertThrows(
              IllegalStateException.class,
              () ->
                  new TableReader(table("orders.as#Task"), new JdbcDatabase(loose))
                      .one("1", null, ReadRules.ALL));
      assertTrue(refused.getMessage().contains("STRICT_TRANS_TABLES"), refused.getMessage());
    }
  }
}
