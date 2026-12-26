package dev.atscript.arbac.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Scope;
import dev.atscript.arbac.Subject;
import dev.atscript.db.ActionRow;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtListController;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** What someone may try to get further than the roles allow. */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class NoWayAroundTest {
  private static Role<String> role(String name, Access<String> access) {
    return Role.<String>named(name).use(access);
  }

  private static Access<String> to(String resource) {
    return Access.to(resource);
  }

  private static Scope mine(int id) {
    return Scope.where(Map.of("id", id));
  }

  static final List<Role<String>> ROLES =
      List.of(
          Role.<String>named("nothing").allow("else", "else"),
          role("ticket-reader", to("Ticket").read()),
          role("ticket-meta", to("Ticket").scope(u -> Scope.ALL.without("estimate")).write(Access.Op.META)),
          role("author1-read", to("Author").read(u -> mine(1))),
          role("author-hidden", to("Author").read(u -> Scope.ALL.without("country", "address.city", "profile.site", "mentorId"))),
          role("person", to("Person").read().write(u -> Scope.ALL.writes("name", "contact").set("contact.mail", "ok@x.nl"))),
          role("person-name", to("Person").write(u -> Scope.ALL.writes("name", "contact.phone"))),
          role("first", to("Ticket").actions(u -> Scope.ALL.without("spent"), "first").actions("second")),
          role("first-only", to("Ticket").actions(u -> Scope.ALL.without("spent"), "first")),
          role("book-set", to("Book").write(u -> Scope.ALL.set("authorId", 1).nestedWrites("author"), Access.Op.INSERT)),
          role("author-nl", to("Author").read(u -> Scope.where(Map.of("country", "nl")))),
          role("book-refs", to("Book").write(u -> Scope.ALL.nestedWrites("author").checkRefs(), Access.Op.INSERT)),
          role("book-read", to("Book").read()),
          role("book-edits", to("Book").write(u -> Scope.ALL.nestedWrites("author").checkRefs(), Access.Op.UPDATE)),
          role("book-blind", to("Book").read(u -> Scope.ALL.without("authorId"))),
          role("author-self", to("Author").write(u -> mine(1).writes("name", "students", "books").nestedWrites("students", "books"), Access.Op.UPDATE)),
          role("authors", to("Author").read()),
          role("author-books", to("Author").read(u -> Scope.ALL.loads("books"))),
          role("author-books-author", to("Author").read(u -> Scope.ALL.loads("books", "books.author"))),
          role("author-toucher", to("Author").actions("touch")),
          role("book-below", to("Book").read(u -> Scope.ALL.without("author.country"))),
          role("author-below", to("Author").read(u -> Scope.ALL.related("books", Scope.ALL.without("author.country")))),
          role("book-typo", to("Book").read(u -> Scope.ALL.without("titel"))),
          role("author-writer", to("Author").write(u -> mine(1).without("country"), Access.Op.UPDATE)),
          role("list", to("List").read(u -> Scope.ALL.without("look.icon"))),
          role("list-rows", to("List").read(u -> Scope.where(Map.of("look.icon", Map.of("$ne", "Secret"))))));

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    Tickets.class, Authors.class, Books.class, People.class, Lists.class,
    Governed.class, Free.class, Elsewhere.class
  })
  static class App {
    @Bean
    DataSource tables() {
      return Served.copy();
    }

    @Bean
    Arbac<String> roles() {
      return new Arbac<>(ROLES);
    }

    @Bean
    CurrentSubject<String> user() {
      return () -> {
        String roles =
            ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
                .getRequest()
                .getHeader("X-Roles");
        return roles == null
            ? null
            : new Subject<>("u", Arrays.asList(roles.split(",")), () -> "someone");
      };
    }
  }

  // ── What the two controllers of the application share

  static class Exports {
    @GetMapping("/secrets")
    public String secrets() {
      return "secret";
    }

    @GetMapping("/notes")
    public String notes() {
      return "notes";
    }
  }

  @RestController
  @RequestMapping("/governed")
  @ArbacResource("vault")
  static class Governed extends Exports {}

  @RestController
  @RequestMapping("/free")
  static class Free extends Exports {}

  /** An endpoint of its own that uses the one of a table. */
  @RestController
  static class Elsewhere {
    private final Tickets tickets;
    private final CurrentAccess<?> access;
    private final Rows<Served.Any> authors;

    Elsewhere(Tickets tickets, CurrentAccess<?> access, Database database) {
      this.tickets = tickets;
      this.access = access;
      this.authors = Rows.of(Served.type("library.as#Author"), database);
    }

    @PostMapping("/mail-in")
    ResponseEntity<byte[]> mailIn(@RequestBody byte[] body) {
      return tickets.update(body);
    }

    @PostMapping("/clean-up/{id}")
    ResponseEntity<byte[]> cleanUp(@PathVariable("id") String id) {
      return tickets.remove(id);
    }

    @GetMapping("/my-authors")
    @ArbacResource("Author")
    @ArbacAction("query")
    List<Map<String, Object>> authors(Grant grant) {
      return access.rows(authors, grant).find(Map.of(), Take.ALL.with("students")).stream()
          .map(Served.Any::toMap)
          .toList();
    }
  }

  @RestController
  @RequestMapping("/tickets")
  static class Tickets extends AtTableController<Served.Any> {
    Tickets(Database database) {
      super(Served.type("views.as#Ticket"), database);
    }

    @PostMapping("/actions/first")
    @AtAction(value = "first", label = "First", fields = "spent")
    void first(ActionRow row) {}

    @AtRefusal("first")
    String no(ActionRow row) {
      return "spent is " + row.number("spent");
    }

    @PostMapping("/actions/second")
    @AtAction(value = "second", label = "Second", fields = "spent")
    void second(ActionRow row) {}

    @AtRefusal("second")
    String never(ActionRow row) {
      return "";
    }
  }

  @RestController
  @RequestMapping("/authors")
  static class Authors extends AtTableController<Served.Any> {
    Authors(Database database) {
      super(Served.type("library.as#Author"), database);
    }

    @PostMapping("/actions/touch")
    @AtAction(value = "touch", label = "Touch", queryTarget = true)
    void touch(@ActionId List<Long> ids) {}

    /** Answers with the row as it is now. */
    @Override
    public ResponseEntity<byte[]> update(@RequestBody byte[] body) {
      super.update(body);
      HttpServletRequest request =
          ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
      return one("1", request);
    }
  }

  @RestController
  @RequestMapping("/books")
  static class Books extends AtTableController<Served.Any> {
    Books(Database database) {
      super(Served.type("library.as#Book"), database);
    }
  }

  @RestController
  @RequestMapping("/people")
  static class People extends AtTableController<Served.Any> {
    People(Database database) {
      super(Served.type("nested.as#Person"), database);
    }
  }

  @RestController
  @RequestMapping("/list")
  @ArbacResource("List")
  static class Lists extends AtListController<Served.Any> {
    Lists() {
      super(
          Served.type("values.as#Status"),
          List.of(
              new Served.Any(
                  Map.of("id", "1", "label", "a", "active", true, "look", Map.of("icon", "Secret"))),
              new Served.Any(
                  Map.of("id", "2", "label", "b", "active", true, "look", Map.of("icon", "Open")))));
    }
  }

  // ── Requests

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  record Answer(int status, String text) {}

  Answer send(String method, String roles, String path, String body) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (roles != null) {
      request.header("X-Roles", roles);
    }
    if (body != null) {
      request.header("Content-Type", "application/json");
    }
    request.method(
        method, body == null ? BodyPublishers.noBody() : BodyPublishers.ofString(body));
    var response = client.send(request.build(), BodyHandlers.ofString());
    return new Answer(response.statusCode(), response.body());
  }

  /** (what is read by POST is no way around either: it answers the same) */
  private Answer get(String roles, String path) throws Exception {
    Answer out = send("GET", roles, path, null);
    String[] parts = path.split("\\?", 2);
    if (parts[0].endsWith("/query") || parts[0].endsWith("/pages")) {
      String body = AtJson.write(Map.of("q", parts.length > 1 ? parts[1] : ""));
      Answer post = send("POST", roles, parts[0], body);
      assertThat(new Answer(post.status, timeless(post.text)))
          .as(path)
          .isEqualTo(new Answer(out.status, timeless(out.text)));
    }
    return out;
  }

  /** (Spring tells when an error was) */
  private static String timeless(String text) {
    return text.replaceFirst("\"timestamp\":\"[^\"]*\",", "");
  }

  private static String q(String text) {
    return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("%3D", "=").replace("%26", "&");
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /** (both controllers have the method of one base class) */
  @Test
  void anInheritedEndpointIsGovernedByItsOwnController() throws Exception {
    assertThat(get(null, "/free/secrets").status).isEqualTo(200);
    assertThat(get(null, "/governed/secrets").status).isEqualTo(401);
    assertThat(get("nothing", "/governed/secrets").status).isEqualTo(403);
  }

  @Test
  void anInheritedEndpointThatIsOpenStaysOpen() throws Exception {
    assertThat(get("nothing", "/governed/notes").status).isEqualTo(403);
    assertThat(get(null, "/free/notes").status).isEqualTo(200);
  }

  @Test
  void whoMayOnlyReadCannotWriteThroughAnotherController() throws Exception {
    Answer direct = send("PATCH", "ticket-reader", "/tickets", "{\"id\":7,\"title\":\"x\"}");
    assertThat(direct.status).isEqualTo(403);
    Answer through = send("POST", "ticket-reader", "/mail-in", "{\"id\":7,\"title\":\"x\"}");
    assertThat(through.status).as(through.text).isEqualTo(403);
  }

  @Test
  void whoMayOnlyReadCannotRemoveThroughAnotherController() throws Exception {
    Answer through = send("POST", "ticket-reader", "/clean-up/9", null);
    assertThat(through.status).as(through.text).isEqualTo(403);
  }

  @Test
  void aReadInsideAWriteShowsNoMoreThanARead() throws Exception {
    String with = q("$with=students($select=id,country)&$select=id");
    Answer read = get("author1-read", "/authors/one/1?" + with);
    assertThat(read.text).contains("\"students\":[]");
    Answer write =
        send("PATCH", "author1-read,author-writer", "/authors?" + with, "{\"id\":1,\"name\":\"me\"}");
    assertThat(write.text).doesNotContain("\"country\"");
  }

  @Test
  void aListHidesFieldsInsideObjects() throws Exception {
    assertThat(get("list", "/list/query").text).doesNotContain("Secret");
  }

  @Test
  void aListKeepsToAConditionOnAFieldInsideAnObject() throws Exception {
    assertThat(get("list-rows", "/list/query").text).doesNotContain("Secret");
  }

  /** (rows are read once for all actions) */
  @Test
  void theReasonOfAnActionTellsNoFieldHiddenFromIt() throws Exception {
    assertThat(get("first-only", "/tickets/meta/actions/38").text).contains("spent is null");
    assertThat(get("first", "/tickets/meta/actions/38").text).contains("spent is null");
  }

  @Test
  void rowsWithinAGrantLoadNoRelatedRowsOutsideOfIt() throws Exception {
    assertThat(get("author1-read", "/my-authors").text).contains("\"students\":[]");
  }

  @Test
  void metaDoesNotNameAFieldItsOwnGrantHides() throws Exception {
    assertThat(get("ticket-meta", "/tickets/meta").text).doesNotContain("estimate");
  }

  // ── Writes ────────────────────────────────────────────────────────────────

  @Test
  void aReplaceLeavesFieldsAloneThatCannotBeWritten() throws Exception {
    assertThat(get("person", "/people/one/P4").text).contains("\"role\":\"boss\"");
    send("PUT", "person-name", "/people", "{\"nick\":\"P4\",\"name\":\"n\"}");
    assertThat(get("person", "/people/one/P4").text).contains("\"role\":\"boss\"");
  }

  /** The row itself, by the way back from a related one. */
  @Test
  void nestedWritesDoNotReachFieldsOfTheRowItselfThatCannotBeWritten() throws Exception {
    send(
        "PATCH", "author-self", "/authors",
        "{\"id\":1,\"students\":{\"$update\":[{\"id\":2,\"mentor\":{\"country\":\"XX\"}}]}}");
    assertThat(get("authors", "/authors/one/1").text).doesNotContain("XX");
  }

  /** Another row of the same table, outside of the filter. */
  @Test
  void nestedWritesDoNotReachRowsOfTheTableOutsideTheScope() throws Exception {
    assertThat(send("PATCH", "author-self", "/authors", "{\"id\":8,\"name\":\"hacked\"}").status)
        .isEqualTo(404);
    String book = "aaaaaaaa-0000-4000-8000-00000000ffff";
    send(
        "PATCH", "author-self", "/authors",
        "{\"id\":1,\"books\":{\"$insert\":[{\"id\":\"" + book
            + "\",\"title\":\"t\",\"stock\":1,\"editorId\":8}]}}");
    send(
        "PATCH", "author-self", "/authors",
        "{\"id\":1,\"books\":{\"$update\":[{\"id\":\"" + book
            + "\",\"editor\":{\"name\":\"hacked\"}}]}}");
    assertThat(get("authors", "/authors/one/8").text).doesNotContain("hacked");
  }

  /** (the row given would set the key itself) */
  @Test
  void aValueOfTheServerHoldsAgainstANestedRow() throws Exception {
    Answer answer =
        send(
            "POST", "book-set", "/books",
            "{\"title\":\"forced\",\"stock\":1,\"author\":{\"name\":\"new\"}}");
    assertThat(answer.status).as(answer.text).isEqualTo(403);
    assertThat(answer.text).contains("Nested writes through \\\"author\\\" are not allowed");
    assertThat(get("book-read", "/books/query?" + q("title=forced")).text).isEqualTo("[]");
  }

  /** The reference to a row that is given inside is checked as one by its key. */
  @Test
  void aNestedRowIsNoWayToReferToOneOutOfReach() throws Exception {
    String body = "{\"title\":\"%s\",\"stock\":1,\"author\":{\"name\":\"n\",\"country\":\"%s\"}}";
    String roles = "book-refs,author-nl";
    Answer mine = send("POST", roles, "/books", body.formatted("mine", "nl"));
    assertThat(mine.status).as(mine.text).isEqualTo(201);
    Answer other = send("POST", roles, "/books", body.formatted("other", "de"));
    assertThat(other.status).as(other.text).isEqualTo(403);
    assertThat(other.text).contains("ARBAC_REFERENCE_OUT_OF_SCOPE");
    assertThat(get("book-read", "/books/query?" + q("title=other")).text).isEqualTo("[]");
  }

  /** A form sends the whole record: a reference it does not change is no news to who can read it. */
  @Test
  void aStoredReferenceMayBeSentAgain() throws Exception {
    Map<?, ?> book = (Map<?, ?>) ((List<?>) AtJson.parse(get("book-read", "/books/query?$limit=1").text)).get(0);
    String stored = "{\"id\":\"" + book.get("id") + "\",\"stock\":3,\"authorId\":" + book.get("authorId");
    assertThat(send("PATCH", "book-edits,book-read", "/books", stored + "}").status).isEqualTo(200);
    for (String roles : List.of("book-edits", "book-edits,book-blind")) {
      Answer hidden = send("PATCH", roles, "/books", stored + "}");
      assertThat(hidden.status).as(hidden.text).isEqualTo(403);
    }
    Answer nested = send("PATCH", "book-edits,book-read", "/books", stored + ",\"author\":{}}");
    assertThat(nested.status).as(nested.text).isEqualTo(403);
    assertThat(nested.text).contains("ARBAC_REFERENCE_OUT_OF_SCOPE");
  }

  /** A client sends an exact number as text, whether there are rules or not. */
  @Test
  void aNumberIsNoDecimal() throws Exception {
    String book = "{\"title\":\"t\",\"stock\":1,\"authorId\":1,\"price\":%s}";
    String roles = "book-refs,authors";
    assertThat(send("POST", roles, "/books", book.formatted("\"5\"")).status).isEqualTo(201);
    Answer number = send("POST", roles, "/books", book.formatted("5"));
    assertThat(number.status).as(number.text).isEqualTo(400);
    assertThat(number.text).contains("TYPE_DECIMAL");
  }

  // ── Queries and bodies ────────────────────────────────────────────────────

  private static final List<String> QUERIES =
      List.of(
          "X=1", "X!=1", "X>1", "$exists=X", "X{1,2}", "X~=/a/", "id=1^X=1", "!(X=1)", "$sort=X",
          "$sort=X:last", "$select=X", "$select=-X", "$select=id,X", "$groupBy=X&$select=X",
          "$groupBy=X&$select=X,count(*)", "$select=sum(X)", "$select=max(X):m",
          "$select=countDistinct(id,X):s", "$select=sum(X+id):s", "$select=(sum(id)+X):s",
          "$groupBy=id&$select=id,(id+X):s", "$groupBy=id&$having=X=1", "$groupBy=id&$sort=X&$select=id",
          "$select=first(id):f&$rowOrder=X", "$select=bucket(X,day):d&$groupBy=d",
          "$from=($groupBy=X&$select=count(*):n)&$select=sum(n):s",
          "$from=($groupBy=id&$select=id,max(X):n)&$select=sum(n):s", "$search=a&$snippet=X", "$with=X",
          "$with=students(X=1)", "$with=students($sort=X)", "$with=students($select=X)",
          "$with=students($select=-X)", "$with=students(students=$some(X=1))", "students=$some(X=1)",
          "students=$none(X=1)", "X=$some(id=1)", "students.X=1", "$select=students.X", "$count&X=1",
          "$count&$sort=X", "X.y=1", "$select=X.y");

  /** (one that is hidden and one there is not are answered alike, but for the name) */
  @Test
  void queriesDoNotTellThatAFieldIsHidden() throws Exception {
    for (String field : List.of("country", "mentorId", "address.city", "profile")) {
      String none = field.contains(".") ? "address.zzzz" : "zzzz";
      for (String at : List.of("/query?", "/pages?", "/one/1?", "/one?id=1&", "/one?", "/meta/actions?")) {
        for (String query : QUERIES) {
          Answer hidden = get("author-hidden", "/authors" + at + q(query.replace("X", field)));
          Answer missing = get("author-hidden", "/authors" + at + q(query.replace("X", none)));
          assertThat(new Answer(hidden.status, hidden.text.replace(field, none)))
              .as(at + query + " " + field)
              .isEqualTo(missing);
        }
      }
    }
  }

  @Test
  void metaDoesNotNameHiddenFields() throws Exception {
    assertThat(get("author-hidden", "/authors/meta").text)
        .contains("students")
        .doesNotContain("country", "city", "site", "mentorId");
  }

  @Test
  void fieldsWithDotsInTheirNamesAreNoWayAroundTheScope() throws Exception {
    assertThat(
            send("PATCH", "person-name", "/people", "{\"nick\":\"P3\",\"contact.phone\":\"7\"}").status)
        .isEqualTo(400);
    send("PATCH", "person-name", "/people", "{\"nick\":\"P3\",\"contact\":{\"mail\":\"evil@x.nl\"}}");
    send("PATCH", "person", "/people", "{\"nick\":\"P3\",\"contact.mail\":\"evil@x.nl\"}");
    assertThat(get("person", "/people/one/P3").text).doesNotContain("evil");
  }

  @Test
  void relationsThatAreNamedAreAllThatFiltersReach() throws Exception {
    String through = "/authors/query?" + q("books=$some(author=$some(name!=zz))");
    Answer refused = get("author-books,book-read", through);
    assertThat(refused.status).as(refused.text).isEqualTo(403);
    assertThat(refused.text).contains("ARBAC_CONTROL_VALUE_NOT_ALLOWED", "books.author");
    for (Answer open :
        List.of(
            get("author-books,book-read", "/authors/query?" + q("books=$some(id!=0)")),
            get("author-books-author,book-read", through))) {
      assertThat(open.status).as(open.text).isEqualTo(200);
    }
  }

  @Test
  void theQueryOfAnActionReachesNoFurtherThanOthers() throws Exception {
    String body = "{\"query\":{\"q\":\"books=$some(author=$some(name!=zz))\",\"dryRun\":true}}";
    Answer refused = send("POST", "author-books,author-toucher,book-read", "/authors/actions/touch", body);
    assertThat(refused.status).as(refused.text).isEqualTo(403);
    assertThat(refused.text).contains("ARBAC_CONTROL_VALUE_NOT_ALLOWED", "books.author");
    Answer open = send("POST", "author-books-author,author-toucher,book-read", "/authors/actions/touch", body);
    assertThat(open.status).as(open.text).isBetween(200, 201);
    assertThat(open.text).contains("\"matched\"");
  }

  /** (the rows of the relation would have the field all the same) */
  @Test
  void aFieldHiddenBelowARelationIsAnErrorOfTheApp() throws Exception {
    for (String path : List.of("/books/query", "/books/meta", "/books/one/1")) {
      Answer answer = get("book-below,authors", path);
      assertThat(answer.status).as(path).isEqualTo(500);
      assertThat(answer.text).doesNotContain("country");
    }
    assertThat(get("author-below", "/authors/query").status).isEqualTo(500);
    // (a name the table does not have is only told of in the log)
    assertThat(get("book-typo", "/books/query").status).isEqualTo(200);
  }

  @Test
  void otherMethodsAndPathsReachNothing() throws Exception {
    assertThat(send("HEAD", null, "/tickets/query", null).status).isEqualTo(401);
    assertThat(send("OPTIONS", null, "/tickets/query", null).text).isEmpty();
    for (String path : List.of("/tickets/query/", "/tickets//query")) {
      assertThat(get(null, path).status).as(path).isEqualTo(404);
    }
  }
}
