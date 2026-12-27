package dev.atscript.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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
@EnabledIfSystemProperty(named = "database.kind", matches = "mongodb:.*")
class MongoTest {
  /** The rows made here, for {@link #close}. */
  private static final int FIRST = 390_000_000;

  private static MongoClient client;
  private static ConnectionString address;
  private static Database database;
  private static AtTable authors;
  private static AtTable books;
  private static AtTable jots;
  private static AtTable tasks;
  private static AtTable swatches;
  private static boolean alone;

  @BeforeAll
  static void open() throws Exception {
    AtGraph graph =
        AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")));
    authors = AtTable.of(graph.type("library.as", "Author"));
    books = AtTable.of(graph.type("library.as", "Book"));
    jots = AtTable.of(graph.type("mongo.as", "Jot"));
    tasks = AtTable.of(graph.type("orders.as", "Task"));
    swatches = AtTable.of(graph.type("swatches.as", "Swatch"));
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

  /** (letters beyond a to z: MongoDB makes no small ones of them) */
  @Test
  void groupsWithoutLetterCaseInAnyAlphabet() {
    var raw = client.getDatabase(address.getDatabase()).getCollection(swatches.name());
    List<String> colors =
        List.of("École", "école", "ÉCOLE", "Ecole", "ΟΔΟΣ", "οδος", "Ёлка", "ёЛКА", "Ⴀx", "ⴀX", "STRASSE", "straße");
    try {
      for (int i = 0; i < colors.size(); i++) {
        raw.insertOne(
            new Document("id", FIRST + i)
                .append("brand", i % 2 == 0 ? "b" : "B")
                .append("colour", colors.get(i))
                .append("size", "mongo-test"));
      }
      TableReader reader = new TableReader(swatches, database);
      String all = "size='mongo-test'&$select=";
      Map<Object, Object> groups = new LinkedHashMap<>();
      for (Object row :
          (List<?>) reader.query(all + "color,count(*):n&$groupBy=color", ReadRules.ALL)) {
        groups.put(((Map<?, ?>) row).get("color"), ((Map<?, ?>) row).get("n"));
      }
      // (the smallest spelling of each; an accent is another letter, and so is ß)
      assertEquals(
          Map.of("ÉCOLE", 3L, "Ecole", 1L, "ΟΔΟΣ", 2L, "Ёлка", 2L, "Ⴀx", 2L, "STRASSE", 1L, "straße", 1L),
          groups);
      assertEquals(
          List.of(Map.of("colors", 7L, "both", 11L)),
          reader.query(
              all + "countDistinct(color):colors,countDistinct(brand,color):both", ReadRules.ALL));
    } finally {
      raw.deleteMany(new Document("size", "mongo-test"));
    }
  }

  /** An empty object, where another row has none, would tell that its write-only field has a value. */
  @Test
  void anObjectWithNothingButAWriteOnlyValueIsLeftOut() {
    var raw = client.getDatabase(address.getDatabase()).getCollection(tasks.name());
    String teamId = tasks.columns().get("teamId").name();
    List<Document> places =
        List.of(new Document("code", "x"), new Document("city", "c").append("code", "x"));
    try {
      for (int i = 0; i < places.size(); i++) {
        raw.insertOne(
            new Document("id", FIRST + i)
                .append("ref", "HIDES-" + i)
                .append(teamId, FIRST)
                .append("place", places.get(i)));
      }
      for (String select : List.of("id,place", "id,place.city")) {
        List<?> rows =
            (List<?>)
                new TableReader(tasks, database)
                    .query("teamId=" + FIRST + "&$sort=id&$select=" + select, ReadRules.ALL);
        assertEquals(2, rows.size());
        assertFalse(((Map<?, ?>) rows.get(0)).containsKey("place"));
        assertEquals(Map.of("city", "c"), ((Map<?, ?>) rows.get(1)).get("place"));
      }
      // (for those who may not see the city it is as if there were no place at all)
      ReadRules rules =
          new ReadRules() {
            @Override
            public boolean visible(String path) {
              return !path.equals("place.city");
            }
          };
      List<?> rows =
          (List<?>)
              new TableReader(tasks, database)
                  .query("teamId=" + FIRST + "&$sort=id&$select=id,place", rules);
      assertEquals(2, rows.size());
      for (Object row : rows) {
        assertFalse(((Map<?, ?>) row).containsKey("place"));
      }
    } finally {
      raw.deleteMany(new Document(teamId, FIRST));
    }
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

  /** The key of a document that the model does not have names the row it was read with. */
  @Test
  void writesARowAsItWasRead() {
    int id = FIRST + 77;
    insert(author(id, "old"));
    TableWriter writer = new TableWriter(authors, database);
    Map<String, Object> row = new TableReader(authors, database).one(String.valueOf(id), null, ReadRules.ALL);
    Object key = row.get("_id");
    row.put("name", "whole");
    writer.replace(row, ReadRules.ALL, WriteRules.ALL);
    assertEquals(key, read(id).get("_id"));
    assertEquals("whole", read(id).get("name"));
    update(new LinkedHashMap<>(Map.of("_id", key, "name", "part")));
    assertEquals("part", read(id).get("name"));
    // (the key of the model goes first)
    update(new LinkedHashMap<>(Map.of("_id", "665fd0000000000000000001", "id", id, "name", "by id")));
    assertEquals("by id", read(id).get("name"));
    for (Object none : List.of("x", 5, true, Map.of("$ne", "x"))) {
      Map<String, Object> patch = new LinkedHashMap<>(Map.of("_id", none, "name", "all"));
      assertEquals(400, assertThrows(RequestException.class, () -> update(patch)).status());
    }
    assertEquals("by id", read(id).get("name"));
  }

  @Test
  void replacesARowWhoseIdIsNull() {
    TableWriter writer = new TableWriter(jots, database);
    Object id =
        writer
            .insert(new LinkedHashMap<>(Map.of("slug", "no id")), null, ReadRules.ALL, WriteRules.ALL)
            .get("insertedId");
    try {
      Map<String, Object> row = new LinkedHashMap<>(Map.of("slug", "no id", "text", "whole"));
      row.put("_id", null);
      writer.replace(row, ReadRules.ALL, WriteRules.ALL);
      assertEquals(
          "whole", new TableReader(jots, database).one((String) id, null, ReadRules.ALL).get("text"));
    } finally {
      writer.remove((String) id, ReadRules.ALL, WriteRules.ALL);
    }
  }

  /** (MongoDB refuses them in a transaction, which several rows are stored in otherwise) */
  @Test
  void storesSeveralRowsWhereTheOldestMakeRoom() throws Exception {
    AtTable traces =
        AtTable.of(
            AtGraph.parse(Files.readString(Path.of(System.getProperty("tables.dir"), "graph.json")))
                .type("mongo.as", "Trace"));
    com.mongodb.client.MongoDatabase raw = client.getDatabase(address.getDatabase());
    Document found = raw.listCollections().filter(new Document("name", traces.name())).first();
    assertEquals(true, ((Document) found.get("options")).get("capped"));
    List<Map<String, Object>> rows = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      rows.add(new LinkedHashMap<>(Map.of("id", FIRST + i, "text", "x")));
    }
    try {
      Map<String, Object> made =
          new TableWriter(traces, database).insert(rows, null, ReadRules.ALL, WriteRules.ALL);
      assertEquals(3, made.get("insertedCount"));
    } finally {
      raw.getCollection(traces.name()).deleteMany(new Document("id", new Document("$gte", FIRST)));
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
