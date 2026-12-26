package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** A query too long for an address, sent in a body: the GET of the same path answers it. */
@SpringBootTest(
    properties = "spring.main.banner-mode=off",
    webEnvironment = WebEnvironment.RANDOM_PORT)
class ReadsByPostTest {
  private static final Path GOLDEN = Path.of("../conformance/golden");

  record Any(Map<String, Object> toMap) implements AtModel {}

  private static AtType<Any> type(AtGraph graph, String file, String name) {
    return new AtType<>(Any.class, graph.type(file, name), row -> new Any(object(row)));
  }

  private static AtType<Any> invoice() {
    try {
      AtGraph graph = AtGraph.parse(Files.readString(GOLDEN.resolve("owners/graph.json")));
      return type(graph, "owned.as", "Invoice");
    } catch (IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  /** What was run, in order. */
  private static final List<String> RAN = new CopyOnWriteArrayList<>();

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    Invoices.class, Own.class, Taken.class, Taking.class, Named.class, Statuses.class, Asked.class
  })
  static class App {
    @Bean
    DataSource tables() throws IOException {
      Path file = Files.createTempFile("reads", ".db");
      file.toFile().deleteOnExit();
      Files.copy(
          GOLDEN.resolve("owners/tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }
  }

  static class All extends AtTableController<Any> {
    All(Database database) {
      super(invoice(), database);
    }

    @Override
    protected Object rowOwner() {
      return ALL_OWNERS;
    }
  }

  @RestController
  @RequestMapping("/invoices")
  @CrossOrigin("https://shop.example")
  static class Invoices extends All {
    Invoices(Database database) {
      super(database);
    }
  }

  /** With methods in place of ours. */
  @RestController
  @RequestMapping("/own/{shop}")
  static class Own extends All {
    Own(Database database) {
      super(database);
    }

    @Override
    public ResponseEntity<byte[]> query(HttpServletRequest request) {
      RAN.add(request.getMethod() + " " + request.getRequestURI() + "?" + request.getQueryString());
      RAN.add(
          request.getParameterMap().entrySet().stream()
              .map(one -> one.getKey() + "=" + String.join(",", one.getValue()))
              .collect(Collectors.joining(";")));
      RAN.add(
          request.getContentType() + " " + request.getHeader("If-None-Match") + " "
              + Collections.list(request.getHeaderNames()).stream().map(String::toLowerCase)
                  .filter(name -> name.startsWith("content") || name.startsWith("x-")).toList());
      if ("no".equals(request.getHeader("X-Who"))) {
        throw RequestException.forbidden("not yours", null, null);
      }
      return ResponseEntity.status(HttpStatus.PARTIAL_CONTENT)
          .header("X-Total", "30")
          .header("Set-Cookie", ResponseCookie.from("seen", "1").build().toString())
          .header("Set-Cookie", ResponseCookie.from("last", "2").build().toString())
          .eTag("\"one\"")
          .body(super.query(request).getBody());
    }

    @Override
    public ResponseEntity<byte[]> pages(HttpServletRequest request) {
      throw new ResponseStatusException(HttpStatus.GONE, "closed");
    }

    @Override
    public ResponseEntity<byte[]> geo(HttpServletRequest request) {
      return ResponseEntity.status(HttpStatus.FOUND).header("Location", "/elsewhere").build();
    }
  }

  /** With an endpoint of its own where one of ours would be. */
  @RestController
  @RequestMapping("/taken")
  static class Taken extends All {
    Taken(Database database) {
      super(database);
    }

    /** (only its name is that of ours) */
    @GetMapping("/found")
    Map<String, Object> query(@RequestParam("q") String q) {
      return Map.of("found", q);
    }

    @PostMapping("/pages")
    void refuse() {
      throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }
  }

  @RestController
  static class Taking {
    @PostMapping("/taken/query")
    Map<String, Object> own() {
      return Map.of("own", true);
    }
  }

  /** The same place, with another name for its variable. */
  @RestController
  static class Named {
    @PostMapping("/own/{name}/geo/more")
    void more() {}
  }

  @RestController
  @RequestMapping("/levels")
  static class Statuses extends AtListController<Any> {
    private static final Map<String, Object> GIVEN = given();

    Statuses() {
      super(
          type(AtGraph.parse(AtJson.write(GIVEN.get("graph"))), "values.as", "Level"),
          list(object(object(GIVEN.get("lists")).get("Level")).get("rows")).stream()
              .map(row -> new Any(object(row)))
              .toList());
    }

    private static Map<String, Object> given() {
      try {
        return object(AtJson.parse(Files.readString(GOLDEN.resolve("lists.json"))));
      } catch (IOException e) {
        throw new java.io.UncheckedIOException(e);
      }
    }
  }

  /** What an app has for all of its endpoints. */
  static class Asked implements WebMvcConfigurer, HandlerInterceptor {
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
      registry.addInterceptor(this).addPathPatterns("/own/**");
    }

    @Override
    public boolean preHandle(
        HttpServletRequest request, HttpServletResponse response, Object handler) {
      RAN.add(request.getMethod());
      return true;
    }
  }

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  @BeforeEach
  void start() {
    RAN.clear();
  }

  private HttpResponse<String> send(
      String method, String at, String type, String body, String... headers) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + at))
            .method(method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    if (type != null) {
      request.header("Content-Type", type);
    }
    if (headers.length > 0) {
      request.headers(headers);
    }
    return client.send(request.build(), BodyHandlers.ofString());
  }

  private HttpResponse<String> get(String at) throws Exception {
    return send("GET", at, null, null);
  }

  private HttpResponse<String> post(String at, String q, String... headers) throws Exception {
    return send("POST", at, "application/json", AtJson.write(Map.of("q", q)), headers);
  }

  private static String address(String q) {
    return q.replace("{", "%7B").replace("}", "%7D").replace("^", "%5E").replace(">", "%3E");
  }

  // ── The answer ────────────────────────────────────────────────────────────

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "/invoices/query|''",
        "/invoices/query|state=late&$sort=-id&$limit=3",
        "/invoices/query|$count",
        "/invoices/query|$groupBy=state&$select=state,count(*):n&$sort=state",
        "/invoices/query|id{ia1,ia2}&$with=customer&$select=id",
        "/invoices/query|nope=1",
        "/invoices/query|state={",
        "/invoices/query|state=la%74e",
        "/invoices/pages|amount>10&$size=2&$page=2&$sort=id",
        "/invoices/geo|$center=1,2",
        "/levels/query|group=Y&$sort=id",
        "/levels/pages|$size=2&$page=2",
        "/levels/query|nope=1",
      })
  void isThatOfTheGet(String at, String q) throws Exception {
    HttpResponse<String> get = get(at + "?" + address(q));
    HttpResponse<String> post = post(at, q);
    assertThat(post.body()).isEqualTo(get.body()).isNotEmpty();
    assertThat(post.statusCode()).isEqualTo(get.statusCode());
    Map<String, List<String>> headers = new LinkedHashMap<>(get.headers().map());
    Map<String, List<String>> given = new LinkedHashMap<>(post.headers().map());
    headers.keySet().removeAll(List.of("date", "transfer-encoding", "content-length"));
    given.keySet().removeAll(List.of("date", "transfer-encoding", "content-length"));
    assertThat(given).isEqualTo(headers);
    assertThat(post(at, "?" + q).body()).isEqualTo(get.body());
  }

  @Test
  void takesAQueryNoAddressCanHold() throws Exception {
    String ids = IntStream.range(0, 5000).mapToObj(i -> "ia" + i).collect(Collectors.joining(","));
    HttpResponse<String> found = post("/invoices/query", "id{" + ids + "}&$select=id&$sort=id&$limit=2");
    assertThat(found.body()).isEqualTo("[{\"id\":\"ia0\",\"version\":0},{\"id\":\"ia1\",\"version\":0}]");
    assertThat(get("/invoices/query?id%7B" + ids + "%7D").statusCode()).isEqualTo(414);
  }

  @Test
  void whatTheAppHasForTheGetCounts() throws Exception {
    HttpResponse<String> found =
        post("/own/a%20b/query", "state=la%74e&state=x+y&$limit=1", "If-None-Match", "\"one\"", "X-Who", "me");
    assertThat(RAN)
        .containsExactly(
            "POST",
            "GET",
            "GET /own/a%20b/query?state=la%74e&state=x+y&$limit=1",
            "state=late,x y;$limit=1",
            "null null [x-who]");
    assertThat(found.statusCode()).isEqualTo(206);
    assertThat(found.headers().allValues("X-Total")).containsExactly("30");
    assertThat(found.headers().allValues("Set-Cookie")).containsExactly("seen=1", "last=2");
    assertThat(found.headers().allValues("ETag")).containsExactly("\"one\"");
    HttpResponse<String> refused = post("/own/1/query", "", "X-Who", "no");
    assertThat(refused.statusCode()).isEqualTo(403);
    assertThat(refused.body()).contains("not yours");
    HttpResponse<String> gone = post("/own/1/pages", "");
    assertThat(gone.statusCode()).isEqualTo(410);
    assertThat(gone.body()).contains("\"status\":410", "/own/1/pages");
    HttpResponse<String> elsewhere = post("/own/1/geo", "");
    assertThat(elsewhere.statusCode()).isEqualTo(302);
    assertThat(elsewhere.headers().allValues("Location")).containsExactly("/elsewhere");
  }

  @Test
  void pagesOfOtherOriginsMayReadSo() throws Exception {
    HttpResponse<String> found = post("/invoices/query", "$limit=1", "Origin", "https://shop.example");
    assertThat(found.statusCode()).isEqualTo(200);
    assertThat(found.headers().allValues("Access-Control-Allow-Origin"))
        .containsExactly("https://shop.example");
    assertThat(post("/invoices/query", "", "Origin", "https://other.example").statusCode())
        .isEqualTo(403);
  }

  // ── What is refused ───────────────────────────────────────────────────────

  @Test
  void whatIsNoQuery() throws Exception {
    String at = "/invoices/query";
    for (String body :
        List.of("", "[]", "null", "\"state=late\"", "{}", "{\"q\":1}", "{\"q\":[\"a=1\"]}", "{")) {
      assertThat(send("POST", at, "application/json", body).statusCode()).as(body).isEqualTo(400);
    }
    String empty = "{\"q\":\"\"}";
    for (String type : Arrays.asList(null, "text/plain", "application/x-www-form-urlencoded", "application/jsonp")) {
      assertThat(send("POST", at, type, empty).statusCode()).as(type).isEqualTo(415);
    }
    for (String type : List.of("application/json, application/json", "application/json;charset=utf-8")) {
      assertThat(send("POST", at, type, empty).statusCode()).as(type).isEqualTo(200);
    }
    HttpResponse<String> cut = post(at, "state=x#&id=1");
    assertThat(cut.statusCode()).isEqualTo(400);
    assertThat(cut.body()).contains("%23", "INVALID_QUERY");
    assertThat(post(at, "state=a\nb").statusCode()).isEqualTo(400);
    assertThat(post(at, "state=a\tb").statusCode()).isEqualTo(400);
    assertThat(post(at + "?state=late", "").statusCode()).isEqualTo(400);
    assertThat(post(at, "state=" + "x".repeat(1_100_000)).statusCode()).isEqualTo(413);
    HttpRequest unknownLength =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + at))
            .header("Content-Type", "application/json")
            .POST(
                BodyPublishers.fromPublisher(
                    BodyPublishers.ofString("{\"q\":\"" + "x".repeat(1_100_000) + "\"}")))
            .build();
    assertThat(client.send(unknownLength, BodyHandlers.ofString()).statusCode()).isEqualTo(413);
  }

  @Test
  void aPathThatLeadsElsewhere() throws Exception {
    for (String shop : List.of("..", "%2e%2e", ".%2E", ".", "%2e", "..;a=1")) {
      assertThat(raw("/own/" + shop + "/query")).as(shop).isIn(400, 404);
    }
    assertThat(RAN).doesNotContain("GET");
  }

  /** The status of a POST to a path as it is written. */
  private int raw(String path) throws Exception {
    try (java.net.Socket socket = new java.net.Socket("localhost", port)) {
      socket
          .getOutputStream()
          .write(
              ("POST " + path + " HTTP/1.1\r\nHost: localhost\r\nContent-Type: application/json\r\n"
                      + "Content-Length: 8\r\nConnection: close\r\n\r\n{\"q\":\"\"}")
                  .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
      String answer = new String(socket.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      return Integer.parseInt(answer.split(" ")[1]);
    }
  }

  @Test
  void moreConditionsAndValuesThanDatabasesTake() throws Exception {
    String at = "/invoices/query";
    assertThat(post(at, many(5000, "id=ia1", "^")).statusCode()).isEqualTo(200);
    assertThat(post(at, "amount{" + many(29_000, "1", ",") + "}").statusCode()).isEqualTo(200);
    List<String> all = new ArrayList<>();
    all.add(many(5001, "id=ia1", "^"));
    all.add("$having=" + many(5001, "n>1", "^") + "&$groupBy=state&$select=state,count(*):n");
    all.add("amount{" + many(30_001, "1", ",") + "}");
    for (String q : all) {
      HttpResponse<String> refused = post(at, q);
      assertThat(refused.statusCode()).isEqualTo(400);
      assertThat(refused.body()).contains("at most");
    }
  }

  private static String many(int count, String text, String between) {
    return String.join(between, Collections.nCopies(count, text));
  }

  // ── Endpoints of the app ──────────────────────────────────────────────────

  @Test
  void anEndpointOfTheAppStays() throws Exception {
    assertThat(post("/taken/query", "").body()).isEqualTo("{\"own\":true}");
    assertThat(post("/taken/pages", "").statusCode()).isEqualTo(403);
    assertThat(get("/taken/found?q=a").body()).isEqualTo("{\"found\":\"a\"}");
    assertThat(post("/taken/found", "q=a").statusCode()).isEqualTo(405);
    assertThat(post("/taken/geo", "$center=1,2").body()).isEqualTo(get("/taken/geo?$center=1,2").body());
    assertThat(get("/taken/query?$limit=1").statusCode()).isEqualTo(200);
    // (a client would send its reads to the endpoint of the app)
    assertThat(get("/taken/meta").body()).doesNotContain("readsByPost");
  }

  @Test
  void metaTellsClients() throws Exception {
    for (String at : List.of("/invoices", "/own/1", "/levels")) {
      assertThat(object(AtJson.parse(get(at + "/meta").body()))).containsEntry("readsByPost", true);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object raw) {
    return (List<Object>) raw;
  }
}
