package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.mongodb.ConnectionString;
import com.mongodb.MongoException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import dev.atscript.AtGraph;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** What the answers compared by {@code conformance/live.ts}, which runs this, do not show. */
@EnabledIfSystemProperty(named = "database.url", matches = "mongodb:.*")
class MongoTest {
  /** The rows made here, for {@link #close}. */
  private static final int FIRST = 390_000_000;

  private static MongoClient client;
  private static ConnectionString address;
  private static Database database;
  private static AtTable authors;
  private static AtTable books;
  private static AtTable jots;
  private static boolean alone;

  @BeforeAll
  static void open() throws Exception {
    AtGraph graph =
        AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    authors = AtTable.of(graph.type("library.as", "Author"));
    books = AtTable.of(graph.type("library.as", "Book"));
    jots = AtTable.of(graph.type("mongo.as", "Jot"));
    address = TableReaderTest.address("0");
    client = MongoClients.create(address);
    database = new MongoDatabase(client, address.getDatabase(), TableReaderTest.CIPHER);
    alone = client.getDatabase("admin").runCommand(new Document("hello", 1)).get("setName") == null;
  }

  @AfterAll
  static void close() {
    com.mongodb.client.MongoDatabase raw = client.getDatabase(address.getDatabase());
    Document made = new Document("$gte", FIRST);
    raw.getCollection(books.name()).deleteMany(new Document("author_id", made));
    raw.getCollection(authors.name()).deleteMany(new Document("id", made));
    client.close();
  }

  private static Map<String, Object> author(int id, String name) {
    return new LinkedHashMap<>(Map.of("id", id, "name", name));
  }

  private static void insert(Map<String, Object> row) {
    new TableWriter(authors, database).insert(row, null, ReadRules.ALL, WriteRules.ALL);
  }

  private static Object update(Map<String, Object> patch) {
    return new TableWriter(authors, database).update(patch, ReadRules.ALL, WriteRules.ALL);
  }

  private static Map<String, Object> read(int id) {
    return new TableReader(authors, database)
        .one(String.valueOf(id), "$with=books($sort=title)", ReadRules.ALL);
  }

  /** The server refuses the second one at once: it is on this side to try it again. */
  @Test
  void startsAgainWhereAnotherWriteIsInTheWay() throws Exception {
    assumeTrue(!alone);
    int id = FIRST + 1;
    insert(author(id, "old"));
    CountDownLatch written = new CountDownLatch(1);
    CompletableFuture<Void> other =
        CompletableFuture.runAsync(
            () ->
                database.transaction(
                    () -> {
                      update(author(id, "first"));
                      written.countDown();
                      pause(400);
                      return null;
                    }));
    written.await();
    List<String> tries = new ArrayList<>();
    database.transaction(
        () -> {
          tries.add("");
          return update(author(id, "second"));
        });
    other.get();
    assertTrue(tries.size() > 1);
    assertEquals("second", read(id).get("name"));
  }

  /** Writing takes related rows out of the row they came in: a second try has to find them. */
  @Test
  void startsAgainWithTheRowsItWasGiven() throws Exception {
    assumeTrue(!alone);
    int id = FIRST + 2;
    insert(author(id, "old"));
    CountDownLatch written = new CountDownLatch(1);
    CompletableFuture<Void> other =
        CompletableFuture.runAsync(
            () ->
                database.transaction(
                    () -> {
                      update(author(id, "first"));
                      written.countDown();
                      pause(400);
                      return null;
                    }));
    written.await();
    Map<String, Object> patch = author(id, "second");
    patch.put(
        "books",
        Map.of("$insert", List.of(Map.of("title", "a", "stock", 1), Map.of("title", "b", "stock", 2))));
    assertEquals("{matchedCount=1, modifiedCount=1}", update(patch).toString());
    other.get();
    Map<String, Object> row = read(id);
    assertEquals("second", row.get("name"));
    assertEquals(
        List.of("a", "b"),
        ((List<?>) row.get("books")).stream().map(book -> ((Map<?, ?>) book).get("title")).toList());
  }

  /** The rows are changed together: none of the changes is lost. */
  @Test
  void losesNoChangeOfSeveral() throws Exception {
    assumeTrue(!alone);
    int id = FIRST + 3;
    insert(author(id, "0"));
    ExecutorService threads = Executors.newFixedThreadPool(6);
    List<Future<?>> all = new ArrayList<>();
    for (int i = 0; i < 60; i++) {
      all.add(
          threads.submit(
              () ->
                  database.transaction(
                      () -> {
                        int now = Integer.parseInt((String) read(id).get("name"));
                        return update(author(id, String.valueOf(now + 1)));
                      })));
    }
    for (Future<?> each : all) {
      each.get();
    }
    threads.shutdown();
    assertEquals("60", read(id).get("name"));
  }

  /** (the operators of the TypeScript server take ids for texts, and find none there is) */
  @Test
  void changesListsOfIds() {
    String[] ids = {"665fd0000000000000000001", "665fd0000000000000000002", "665fd0000000000000000003"};
    TableWriter writer = new TableWriter(jots, database);
    TableReader reader = new TableReader(jots, database);
    Map<String, Object> row = new LinkedHashMap<>(Map.of("slug", "listed", "seen", List.of(ids[0], ids[1])));
    Object id = writer.insert(row, null, ReadRules.ALL, WriteRules.ALL).get("insertedId");
    try {
      Map<String, Object> patch = new LinkedHashMap<>(Map.of("_id", id));
      patch.put("seen", new LinkedHashMap<>(Map.of("$remove", List.of(ids[0]), "$insert", List.of(ids[2]))));
      writer.update(patch, ReadRules.ALL, WriteRules.ALL);
      assertEquals(
          List.of(ids[1], ids[2]), reader.one((String) id, null, ReadRules.ALL).get("seen"));
      assertEquals(1, ((List<?>) reader.query("seen=" + ids[2], ReadRules.ALL)).size());
    } finally {
      writer.remove((String) id, ReadRules.ALL, WriteRules.ALL);
    }
  }

  @Test
  void tellsWhenTheDatabaseIsBusy() {
    assumeTrue(!alone);
    RequestException busy =
        assertThrows(
            RequestException.class,
            () ->
                database.transaction(
                    () -> {
                      throw new MongoException(112, "Write conflict");
                    }));
    assertEquals(503, busy.status());
    assertEquals("SERIALIZATION_FAILURE", busy.body().get("code"));
  }

  /** (as the document has them, also a name of its own and one that is not there) */
  @Test
  void leavesWhatAReplaceMayNotWrite() {
    int id = FIRST + 20;
    Map<String, Object> row = author(id, "old");
    row.put("country", "nl");
    row.put("address", new LinkedHashMap<>(Map.of("city", "Bath")));
    insert(row);
    WriteRules rules =
        new WriteRules() {
          @Override
          public Set<String> kept() {
            return Set.of("country", "address", "profile", "mentorId");
          }
        };
    new TableWriter(authors, database).replace(author(id, "new"), ReadRules.ALL, rules);
    Document stored =
        client
            .getDatabase(address.getDatabase())
            .getCollection(authors.name())
            .find(new Document("id", id))
            .first();
    stored.remove("_id");
    assertEquals(
        Set.of("id", "name", "country_code", "address"), stored.keySet(), stored::toString);
    assertEquals("new", stored.get("name"));
    assertEquals("NL", stored.get("country_code"));
    assertEquals(new Document("city", "Bath"), stored.get("address"));
  }

  @Test
  void leavesAPartOfAnObjectInAReplace() {
    int id = FIRST + 21;
    Map<String, Object> row = author(id, "old");
    row.put("address", new LinkedHashMap<>(Map.of("city", "Bath", "street", "High St")));
    insert(row);
    WriteRules rules =
        new WriteRules() {
          @Override
          public Set<String> kept() {
            return Set.of("address.street");
          }
        };
    TableWriter writer = new TableWriter(authors, database);
    Map<String, Object> change = author(id, "new");
    change.put("address", new LinkedHashMap<>(Map.of("city", "$Rome")));
    writer.replace(change, ReadRules.ALL, rules);
    assertEquals(Map.of("city", "$Rome", "street", "High St"), read(id).get("address"));

    // (one that is not sent is left as a whole, and null is a value)
    writer.replace(author(id, "new"), ReadRules.ALL, rules);
    assertEquals(Map.of("city", "$Rome", "street", "High St"), read(id).get("address"));
    change.put("address", null);
    writer.replace(change, ReadRules.ALL, rules);
    assertEquals(null, read(id).get("address"));
  }

  @Test
  void takesBackWhatFails() {
    int id = FIRST + 4;
    assertThrows(
        IllegalStateException.class,
        () ->
            database.transaction(
                () -> {
                  insert(author(id, "gone"));
                  throw new IllegalStateException();
                }));
    // (one server alone cannot)
    if (alone) {
      assertEquals("gone", read(id).get("name"));
    } else {
      assertThrows(RequestException.class, () -> read(id));
    }
  }

  private static void pause(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
