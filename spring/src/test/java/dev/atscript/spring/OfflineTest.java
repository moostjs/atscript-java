package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.FieldCipher;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * {@code @db.http.offline}: each answer says whether its rows may be kept on the device, and whom it is
 * for. Tables without the annotation answer as if there was no such thing.
 */
@SpringBootTest(
    properties = "spring.main.banner-mode=off",
    webEnvironment = WebEnvironment.RANDOM_PORT)
class OfflineTest {
  private static final Path DIR = Path.of("../conformance/golden/sqlite");
  private static final String ROWS = "Atscript-Offline";
  private static final String OWNER = "Atscript-Offline-Owner";
  private static final String BOOK = "aaaaaaaa-0000-4000-8000-000000000001";

  /** The recorded models, with the annotation on some. */
  private static final AtGraph GRAPH =
      graph(
          Map.of(
              "library.as#Book", "all",
              "library.as#Tag", true,
              "library.as#Copy", true,
              "places.as#Place", "all",
              "search.as#Article", "all",
              "search.as#Writer", "all",
              "vault.as#Vault", "all",
              "nested.as#Remark", "all"));

  /** The same, and the table between books and tags has it as well. */
  private static final AtGraph JOINED =
      graph(
          Map.of(
              "library.as#Book", true, "library.as#Tag", true, "library.as#BookTag", true));

  record Any(Map<String, Object> toMap) implements AtModel {}

  private static final AtGraph LISTS =
      graph(
          object(read(DIR.resolve("../lists.json")).get("graph")), Map.of("values.as#Level", "all"));

  private static Map<String, Object> read(Path file) {
    try {
      return object(AtJson.parse(Files.readString(file)));
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static AtGraph graph(Map<String, Object> kept) {
    return graph(read(DIR.resolve("graph.json")), kept);
  }

  private static AtGraph graph(Map<String, Object> graph, Map<String, Object> kept) {
    kept.forEach(
        (type, value) -> {
          String[] name = type.split("#");
          Object at = object(object(graph.get("files")).get(name[0])).get(name[1]);
          Map<String, Object> node =
              object(((List<?>) graph.get("nodes")).get(((Number) at).intValue()));
          object(node.get("m")).put("db.http.offline", value);
        });
    return AtGraph.parse(AtJson.write(graph));
  }

  private static AtType<Any> type(AtGraph graph, String file, String name) {
    return new AtType<>(Any.class, graph.type(file, name), row -> new Any(object(row)));
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    Books.class, Joined.class, Authors.class, Places.class, Articles.class, Writers.class,
    Vaults.class, Remarks.class, Levels.class
  })
  static class App {
    @Bean
    DataSource tables() throws IOException {
      Path file = Files.createTempFile("offline", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }

    @Bean
    OfflineOwner offlineOwner() {
      return () ->
          ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
              .getRequest()
              .getHeader("X-User");
    }

    @Bean
    FieldCipher cipher() {
      return new FieldCipher("one", Map.of("one", "0123456789abcdef".repeat(4)));
    }
  }

  @RestController
  @RequestMapping("/books")
  static class Books extends AtTableController<Any> {
    Books(Database database) {
      super(type(GRAPH, "library.as", "Book"), database);
    }
  }

  @RestController
  @RequestMapping("/joined")
  static class Joined extends AtReadOnlyTableController<Any> {
    Joined(Database database) {
      super(type(JOINED, "library.as", "Book"), database);
    }
  }

  @RestController
  @RequestMapping("/authors")
  static class Authors extends AtReadOnlyTableController<Any> {
    Authors(Database database) {
      super(type(GRAPH, "library.as", "Author"), database);
    }
  }

  @RestController
  @RequestMapping("/places")
  static class Places extends AtReadOnlyTableController<Any> {
    Places(Database database) {
      super(type(GRAPH, "places.as", "Place"), database);
    }
  }

  @RestController
  @RequestMapping("/articles")
  static class Articles extends AtReadOnlyTableController<Any> {
    Articles(Database database) {
      super(type(GRAPH, "search.as", "Article"), database);
    }
  }

  @RestController
  @RequestMapping("/writers")
  static class Writers extends AtReadOnlyTableController<Any> {
    Writers(Database database) {
      super(type(GRAPH, "search.as", "Writer"), database);
    }
  }

  @RestController
  @RequestMapping("/vaults")
  static class Vaults extends AtReadOnlyTableController<Any> {
    Vaults(Database database) {
      super(type(GRAPH, "vault.as", "Vault"), database);
    }
  }

  @RestController
  @RequestMapping("/remarks")
  static class Remarks extends AtReadOnlyTableController<Any> {
    Remarks(Database database) {
      super(type(GRAPH, "nested.as", "Remark"), database);
    }
  }

  @RestController
  @RequestMapping("/levels")
  static class Levels extends AtListController<Any> {
    Levels() {
      super(
          type(LISTS, "values.as", "Level"),
          List.of(new Any(Map.of("id", 1, "name", "First", "group", "a"))));
    }
  }

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  private HttpResponse<String> ask(String method, String at, String body, String... headers)
      throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + at))
            .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    for (int i = 0; i < headers.length; i += 2) {
      request.header(headers[i], headers[i + 1]);
    }
    return client.send(request.build(), BodyHandlers.ofString());
  }

  private static String header(HttpResponse<String> answer, String name) {
    return answer.headers().firstValue(name).orElse(null);
  }

  private String rows(String at) throws Exception {
    HttpResponse<String> answer = ask("GET", at, null);
    assertThat(answer.statusCode()).as(at + " " + answer.body()).isEqualTo(200);
    return header(answer, ROWS);
  }

  private Map<String, Object> meta(String at) throws Exception {
    return object(AtJson.parse(ask("GET", at + "/meta", null).body()));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  // ── The mark on an answer ─────────────────────────────────────────────────

  @ParameterizedTest
  @ValueSource(
      strings = {
        "/books/query", "/books/query?$select=id", "/books/query?$select=sum(stock):total",
        "/books/query?$count", "/books/pages?$size=1", "/books/one/" + BOOK,
        "/books/one?id=" + BOOK, "/books/pages?$page=1&$size=5000",
        "/places/geo?$center=5,52"
      })
  void rowsOfTheTableMayBeKept(String at) throws Exception {
    assertThat(rows(at)).isEqualTo("all");
  }

  @ParameterizedTest
  @ValueSource(strings = {"query", "pages"})
  void alsoWhenTheyAreAskedForByPost(String how) throws Exception {
    HttpResponse<String> answer = ask("POST", "/books/" + how, "{\"q\":\"stock>1\"}", "X-User", "u");
    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(header(answer, ROWS)).isEqualTo("all");
    assertThat(header(answer, OWNER)).hasSize(22);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/levels/query", "/levels/pages", "/levels/one/1", "/levels/one?id=1"})
  void aListHasItToo(String at) throws Exception {
    assertThat(rows(at)).isEqualTo("all");
  }

  /** (or rows of a table without the annotation came onto the device in the answer of another) */
  @ParameterizedTest
  @CsvSource({
    "/books, copies, all",
    "/books, author,",
    "/books, copies.shelf,",
    "/books, 'copies($with=shelf)',",
    "/books, 'copies,author',",
    "/books, tags,",
    "/joined, tags, seen",
    "/joined, 'tags($with=books)', seen",
    "/joined, 'tags($with=books($with=author))',",
    "/joined, copies,",
  })
  void relatedRowsNeedItOnEveryTable(String table, String with, String expected) throws Exception {
    for (String how : List.of("/query?", "/pages?", "/one/" + BOOK + "?")) {
      assertThat(rows(table + how + "$with=" + with)).as(how).isEqualTo(expected);
      String hidden =
          "%24%77ith=" + URLEncoder.encode(with, StandardCharsets.UTF_8);
      assertThat(rows(table + how + hidden)).as(how + hidden).isEqualTo(expected);
    }
  }

  @Test
  void aTableWithoutTheAnnotationTellsNothing() throws Exception {
    HttpResponse<String> answer = ask("GET", "/authors/query", null, "X-User", "u");
    assertThat(answer.statusCode()).isEqualTo(200);
    assertThat(answer.headers().map().keySet())
        .noneMatch(name -> name.toLowerCase().startsWith("atscript"));
  }

  @Test
  void anEncryptedFieldTurnsItOff() throws Exception {
    assertThat(rows("/vaults/query?$select=id")).isNull();
    assertThat(meta("/vaults")).doesNotContainKeys("offline", "emptyValues");
  }

  @Test
  void neitherWritesNorActionsHaveIt() throws Exception {
    HttpResponse<String> written =
        ask("PATCH", "/books", "{\"id\":\"" + BOOK + "\",\"stock\":4}", "X-User", "u");
    assertThat(written.statusCode()).isEqualTo(200);
    assertThat(header(written, ROWS)).isNull();
    assertThat(header(written, OWNER)).isNull();
    assertThat(rows("/books/meta/actions/" + BOOK)).isNull();
  }

  // ── Whom it is for ────────────────────────────────────────────────────────

  @Test
  void theOwnerIsTold() throws Exception {
    String ann = header(ask("GET", "/books/query", null, "X-User", "u1"), OWNER);
    // (the hash a TypeScript server gives the same user)
    assertThat(ann).isEqualTo("FOKZ8j8-7AB0tVj-U7VdEU");
    assertThat(header(ask("GET", "/authors/meta", null, "X-User", "u1"), OWNER)).isEqualTo(ann);
    assertThat(header(ask("GET", "/levels/meta", null, "X-User", "u1"), OWNER)).isEqualTo(ann);
    assertThat(header(ask("GET", "/levels/query", null, "X-User", "u1"), OWNER)).isEqualTo(ann);
    assertThat(header(ask("GET", "/books/query", null, "X-User", "u2"), OWNER))
        .hasSize(22)
        .isNotEqualTo(ann);
    assertThat(header(ask("GET", "/books/query", null), OWNER)).isNull();
    assertThat(header(ask("GET", "/books/meta", null), OWNER)).isNull();
  }

  @Test
  void alsoWhenNothingChanged() throws Exception {
    HttpResponse<String> first = ask("GET", "/books/meta", null, "X-User", "u1");
    HttpResponse<String> again =
        ask("GET", "/books/meta", null, "X-User", "u2", "If-None-Match", header(first, "ETag"));
    assertThat(again.statusCode()).isEqualTo(304);
    assertThat(header(again, OWNER)).hasSize(22).isNotEqualTo(header(first, OWNER));
  }

  // ── What /meta tells ──────────────────────────────────────────────────────

  @Test
  void metaTellsWhatMayBeKept() throws Exception {
    assertThat(meta("/books")).containsEntry("offline", "all").containsEntry("emptyValues", "unknown");
    assertThat(meta("/joined")).containsEntry("offline", "seen").doesNotContainKey("emptyValues");
    assertThat(meta("/levels")).containsEntry("offline", "all").doesNotContainKey("emptyValues");
    // (a whole table needs a key)
    assertThat(meta("/remarks")).containsEntry("offline", "seen");
    assertThat(meta("/authors")).doesNotContainKeys("offline", "emptyValues");
  }

  @Test
  void metaTellsWhatASearchReads() throws Exception {
    assertThat(searched("/articles")).containsExactly("body", "code", "intro", "refNo", "title");
    assertThat(searched("/writers"))
        .containsExactly("badge", "home.city", "level", "name", "nick", "number");
    assertThat(searched("/levels")).containsExactly("name");
    assertThat(searched("/joined")).isEmpty();
  }

  private TreeSet<String> searched(String at) throws Exception {
    TreeSet<String> out = new TreeSet<>();
    object(meta(at).get("fields"))
        .forEach(
            (path, told) -> {
              if (object(told).containsKey("searchable")) {
                out.add(path);
              }
            });
    return out;
  }
}
