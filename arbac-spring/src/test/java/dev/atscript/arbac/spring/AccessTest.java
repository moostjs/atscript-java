package dev.atscript.arbac.spring;

import static dev.atscript.arbac.spring.Served.object;
import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.arbac.Access;
import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Grant;
import dev.atscript.arbac.Role;
import dev.atscript.arbac.Scope;
import dev.atscript.arbac.Subject;
import dev.atscript.db.ActionRow;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtActionsFrom;
import dev.atscript.spring.AtListController;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Actions, lists, forms and endpoints of the application under roles: what the security tests of
 * {@code @aooth/arbac-moost} make sure of there. (Tickets 2, 11, 20, 38 and 47 are those of agent 2;
 * 3, 21, 30, 39, 48 and 57 those of agent 3. 47, 48 and 57 have more than ten hours spent.)
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
class AccessTest {
  static final List<String> CALLS = new CopyOnWriteArrayList<>();

  // ── The app ───────────────────────────────────────────────────────────────

  private static Scope agent(int id) {
    return Scope.where(Map.of("agentId", id));
  }

  private static Role<String> role(String name, Access<String> access) {
    return Role.<String>named(name).use(access);
  }

  static final List<Role<String>> ROLES =
      List.of(
          role("lead", Access.<String>to("Ticket").read()),
          role("reader2", Access.<String>to("Ticket").read(user -> agent(2))),
          role("reader-blind", Access.<String>to("Ticket").read(user -> Scope.ALL.without("spent"))),
          role(
              "triage",
              Access.<String>to("Ticket").actions(user -> agent(2), "approve", "close", "peek")),
          role(
              "closer-alone",
              Access.<String>to("Ticket").read(user -> Scope.ALL.loads()).actions("close")),
          role("agents", Access.<String>to("Agent").read()),
          role("closer", Access.<String>to("Ticket").actions("close")),
          role(
              "blind",
              Access.<String>to("Ticket")
                  .actions(user -> Scope.ALL.without("spent", "title"), "close", "peek")),
          role("purger", Access.<String>to("Ticket").actions(user -> agent(2), "purge", "export")),
          role("tagger", Access.<String>to("Ticket").actions("tag")),
          role("writer", Access.<String>to("Ticket").write()),
          role("board", Access.<String>to("TicketRow").read()),
          role("board-closer", Access.<String>to("TicketRow").actions("close", "approve")),
          role("books", Access.<String>to("Book").read()),
          role("tags", Access.<String>to("Tag").read()),
          role("levels", Access.<String>to("Level").read()),
          role(
              "some-levels",
              Access.<String>to("Level")
                  .read(user -> Scope.where(Map.of("id", Map.of("$ne", 2))).without("group"))),
          Role.<String>named("tooler").allow("tools", "pick"));

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @Import({
    TicketController.class, BoardController.class, TagController.class, BookController.class,
    LevelController.class,    ToolController.class, OpenController.class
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

    /** (a header is enough to tell who asks: signing in is not what is tested) */
    @Bean
    CurrentSubject<String> user() {
      return () -> {
        String roles =
            ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes())
                .getRequest()
                .getHeader("X-Roles");
        if ("broken".equals(roles)) {
          throw new IllegalStateException("the table of users is on fire");
        }
        return roles == null
            ? null
            : new Subject<>("u", Arrays.asList(roles.split(",")), () -> "someone");
      };
    }
  }

  /** What a tag is given for, as a form. */
  public record TagForm(Map<String, Object> toMap) implements AtModel {
    public static final AtType<TagForm> TYPE =
        new AtType<>(
            TagForm.class,
            Served.GRAPH.type("library.as", "BookTag"),
            row -> new TagForm(object(row)));
  }

  @RestController
  @RequestMapping("/tickets")
  static class TicketController extends AtTableController<Served.Any> {
    private final Rows<Served.Any> tickets;

    TicketController(Database database) {
      super(Served.type("views.as#Ticket"), database);
      this.tickets = Rows.of(Served.type("views.as#Ticket"), database);
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve")
    void approve(@ActionId long id) {
      CALLS.add("approve " + id);
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek", fields = {"title", "spent"})
    Map<String, Object> peek(ActionRow row) {
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("title", row.string("title"));
      out.put("spent", row.number("spent"));
      return out;
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close", fields = "spent", queryTarget = true, batchSize = 2)
    void close(@ActionId List<Long> ids) {
      CALLS.add("close " + ids);
    }

    @AtRefusal("close")
    String late(ActionRow row) {
      return row.number("spent") != null && row.number("spent") > 10 ? "Too late" : null;
    }

    @PostMapping("/actions/purge")
    @AtAction(value = "purge", label = "Purge")
    Map<String, Object> purge(Grant grant) {
      CALLS.add("purge");
      return Map.of("mine", tickets.count(grant.filter()));
    }

    @PostMapping("/actions/tag")
    @AtAction(value = "tag", label = "Tag")
    void tag(@ActionId long id, @ActionInput TagForm form) {
      CALLS.add("tag " + id);
    }

    @GetMapping("/export")
    Map<String, Object> export(Grant grant) {
      return Map.of("mine", tickets.count(grant.filter()));
    }

    @ArbacPublic
    @GetMapping("/help")
    String help() {
      return "Ask someone";
    }
  }

  @RestController
  @RequestMapping("/board")
  @AtActionsFrom(TicketController.class)
  static class BoardController extends AtReadOnlyTableController<Served.Any> {
    BoardController(Database database) {
      super(Served.type("views.as#TicketRow"), database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, java.util.Set<String> fields) {}
  }

  @RestController
  @RequestMapping("/tags")
  static class TagController extends AtReadOnlyTableController<Served.Any> {
    TagController(Database database) {
      super(Served.type("library.as#Tag"), database);
    }
  }

  @RestController
  @RequestMapping("/levels")
  static class LevelController extends AtListController<Served.Any> {
    LevelController() {
      super(
          Served.type("values.as#Level"),
          List.of(
              new Served.Any(Map.of("id", 1L, "name", "Low", "group", "calm")),
              new Served.Any(Map.of("id", 2L, "name", "High", "group", "urgent"))));
    }
  }

  @RestController
  @RequestMapping("/books")
  static class BookController extends AtReadOnlyTableController<Served.Any> {
    BookController(Database database) {
      super(Served.type("library.as#Book"), database);
    }
  }

  @RestController
  @ArbacResource("tools")
  static class ToolController {
    @GetMapping("/tools/choose")
    @ArbacAction("pick")
    String choose() {
      return "chosen";
    }

    @GetMapping("/tools/sharpen")
    String sharpen() {
      return "sharp";
    }

    @ArbacPublic
    @GetMapping("/tools/list")
    String list() {
      return "none";
    }
  }

  /** (nothing says that roles are to decide about it) */
  @RestController
  static class OpenController {
    @GetMapping("/open")
    String open() {
      return "open";
    }
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  @LocalServerPort private int port;
  private final HttpClient client = HttpClient.newHttpClient();

  @BeforeEach
  void forget() {
    CALLS.clear();
  }

  private record Answer(int status, String text) {
    Object json() {
      return AtJson.parse(text);
    }

    Object get(String key) {
      return object(json()).get(key);
    }
  }

  private Answer send(String roles, String path, String body, String... headers) throws Exception {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (roles != null) {
      request.header("X-Roles", roles);
    }
    if (headers.length > 0) {
      request.headers(headers);
    }
    if (body != null) {
      request.header("Content-Type", "application/json").POST(BodyPublishers.ofString(body));
    }
    HttpResponse<String> response = client.send(request.build(), BodyHandlers.ofString());
    return new Answer(response.statusCode(), response.body());
  }

  private Answer get(String roles, String path) throws Exception {
    return send(roles, path, null);
  }

  private Answer run(String roles, String action, String ids) throws Exception {
    return send(roles, "/tickets/actions/" + action, "{\"ids\":" + ids + "}");
  }

  private Answer query(String roles, String path, String query, boolean dry) throws Exception {
    return send(
        roles, path, "{\"query\":{\"q\":\"" + query + "\"" + (dry ? ",\"dryRun\":true" : "") + "}}");
  }

  /** What each row of an answer can have, by its id. */
  private static Map<Object, Object> offered(Answer answer) {
    assertThat(answer.status).as(answer.text).isEqualTo(200);
    Map<Object, Object> out = new LinkedHashMap<>();
    for (Object row : (List<?>) answer.json()) {
      out.put(object(row).get("id"), object(row).get("$actions"));
    }
    return out;
  }

  private static List<Object> named(Answer meta) {
    assertThat(meta.status).as(meta.text).isEqualTo(200);
    return ((List<?>) meta.get("actions")).stream().map(one -> object(one).get("name")).toList();
  }

  private static void assertRefused(Answer answer) {
    assertThat(answer.status).as(answer.text).isEqualTo(403);
    assertThat(CALLS).isEmpty();
  }

  // ── Who asks ──────────────────────────────────────────────────────────────

  @Test
  void aRequestFromNobodyIsRefusedAndNotToldWhy() throws Exception {
    Answer nobody = get(null, "/tickets/query");
    assertThat(nobody.status).isEqualTo(401);
    assertThat(nobody.json())
        .isEqualTo(
            Map.of(
                "message", "Not authorized", "code", "ARBAC_NOT_AUTHORIZED", "statusCode", 401L,
                "error", "Unauthorized"));
    // (nobody is sent to sign in again because the database is down)
    Answer broken = get("broken", "/tickets/query");
    assertThat(broken.status).isEqualTo(500);
    assertThat(broken.text).doesNotContain("fire");
    assertThat(get("unheard-of", "/tickets/query").status).isEqualTo(403);
    for (String path : List.of("/board/meta", "/levels/query", "/tickets/export", "/tools/choose")) {
      assertThat(get(null, path).status).as(path).isEqualTo(401);
    }
  }

  // ── Endpoints of the app ──────────────────────────────────────────────────

  @Test
  void endpointsOfTheAppAreActionsToo() throws Exception {
    assertThat(get("purger", "/tickets/export").json()).isEqualTo(Map.of("mine", 5L));
    Answer refused = get("lead", "/tickets/export");
    assertThat(refused.status).isEqualTo(403);
    assertThat(refused.get("params")).isEqualTo(Map.of("action", "export", "resource", "Ticket"));
    assertThat(get("tooler", "/tools/choose").text).isEqualTo("chosen");
    assertThat(get("lead", "/tools/choose").status).isEqualTo(403);
    assertThat(get("tooler", "/tools/sharpen").get("params"))
        .isEqualTo(Map.of("action", "sharpen", "resource", "tools"));
  }

  @Test
  void whatIsNotGovernedIsLeftAlone() throws Exception {
    for (String path : List.of("/tickets/help", "/tools/list", "/open")) {
      assertThat(get(null, path).status).as(path).isEqualTo(200);
    }
  }

  // ── Actions on rows ───────────────────────────────────────────────────────

  @Test
  void anActionRunsOnlyOnTheRowsItIsAllowedFor() throws Exception {
    assertThat(run("triage", "approve", "{\"id\":2}").status).isEqualTo(200);
    assertThat(CALLS).containsExactly("approve 2");
    Answer foreign = run("triage", "approve", "{\"id\":3}");
    assertThat(foreign.status).isEqualTo(404);
    assertThat(foreign).isEqualTo(run("triage", "approve", "{\"id\":999}"));
    // (what may be read does not count)
    assertThat(run("lead,triage", "approve", "{\"id\":3}")).isEqualTo(foreign);
    assertThat(CALLS).hasSize(1);
  }

  @Test
  void severalRowsAreRefusedAlikeWhetherTheyAreThereOrNot() throws Exception {
    Answer foreign = run("triage", "close", "[{\"id\":2},{\"id\":3},{\"id\":57}]");
    assertThat(foreign.status).isEqualTo(409);
    Answer missing = run("triage", "close", "[{\"id\":2},{\"id\":998},{\"id\":999}]");
    assertThat(foreign.text.replace("3}", "998}").replace("57}", "999}")).isEqualTo(missing.text);
    assertThat(foreign.text).doesNotContain("Too late");
    assertThat(CALLS).isEmpty();
  }

  @Test
  void anActionWithoutAGrantIsRefused() throws Exception {
    assertRefused(run("lead", "approve", "{\"id\":2}"));
    assertRefused(run("lead", "close", "[{\"id\":2}]"));
    assertRefused(send("lead,triage", "/tickets/actions/purge", "null"));
    assertRefused(send("lead,triage", "/tickets/actions/purge", "{}"));
    assertThat(send("purger", "/tickets/actions/purge", "{}").json())
        .isEqualTo(Map.of("mine", 5L));
  }

  @Test
  void anActionDoesNotSeeHiddenFields() throws Exception {
    assertThat(run("triage", "peek", "{\"id\":2}").json())
        .isEqualTo(AtJson.parse("{\"title\":\"true\",\"spent\":0.25}"));
    assertThat(run("blind", "peek", "{\"id\":2}").json())
        .isEqualTo(AtJson.parse("{\"title\":null,\"spent\":null}"));
    // (nor does what may refuse it: the reason would tell)
    assertThat(run("closer", "close", "[{\"id\":57}]").text).contains("Too late");
    assertThat(run("blind", "close", "[{\"id\":57}]").status).isEqualTo(200);
  }

  @Test
  void rowsTellWhatTheyCanHave() throws Exception {
    String path = "/tickets/query?id%7B2,3,47%7D&$actions=true&$sort=id";
    Answer rows = get("lead,triage", path);
    assertThat(offered(rows))
        .isEqualTo(
            Map.of(
                2L, List.of("approve", "peek", "close"), 3L, List.of(), 47L,
                List.of("approve", "peek")));
    assertThat(rows.text).contains("\"$disabledReasons\":{\"close\":\"Too late\"}");
    // (who may do nothing is told nothing about it)
    assertThat(offered(get("lead", path)).values()).hasSize(3).containsOnlyNulls();
    assertThat(get("reader-blind,closer", path).text).doesNotContain("Too late", "spent");
    assertThat(get("lead,blind", path).text).doesNotContain("Too late");
    assertThat(named(get("lead,triage", "/tickets/meta")))
        .containsExactly("approve", "peek", "close");
    assertThat(named(get("lead", "/tickets/meta"))).isEmpty();
  }

  @Test
  void whatARowCanHaveNeedsNoRightToReadIt() throws Exception {
    assertThat(get("triage", "/tickets/query").status).isEqualTo(403);
    assertThat(get("triage", "/tickets/one/2").status).isEqualTo(403);
    assertThat(get("triage", "/tickets/meta/actions/2").json())
        .isEqualTo(Map.of("actions", List.of("approve", "peek", "close")));
    assertThat(get("triage", "/tickets/meta/actions?id=47").json())
        .isEqualTo(
            Map.of(
                "actions", List.of("approve", "peek"), "disabledReasons",
                Map.of("close", "Too late")));
    Answer foreign = get("triage", "/tickets/meta/actions/3");
    assertThat(foreign.json()).isEqualTo(Map.of("actions", List.of()));
    assertThat(foreign).isEqualTo(get("triage", "/tickets/meta/actions/999"));
    assertThat(get("lead", "/tickets/meta/actions/2").status).isEqualTo(403);
  }

  // ── All rows a query finds ────────────────────────────────────────────────

  @Test
  void aQueryFindsRowsThatMayBeReadAndActedOn() throws Exception {
    String close = "/tickets/actions/close";
    assertThat(query("lead,triage", close, "", true).json()).isEqualTo(Map.of("matched", 5L));
    assertThat(query("reader2,closer", close, "", true).json()).isEqualTo(Map.of("matched", 5L));
    assertThat(query("lead,triage", close, "agentId=3", false).get("matched")).isEqualTo(0L);
    assertRefused(query("triage", close, "", true));
    assertRefused(query("triage", close, "", false));
    assertRefused(query("lead", close, "", true));
    assertThat(query("lead,triage", close, "spent<3", false).status).isEqualTo(200);
    assertThat(CALLS).containsExactly("close [2, 11]");
  }

  @Test
  void aQueryNamesFieldsThatMayBeRead() throws Exception {
    String close = "/tickets/actions/close";
    assertThat(query("lead,blind", close, "spent>13", true).json())
        .isEqualTo(Map.of("matched", 5L));
    Answer hidden = query("reader-blind,closer", close, "spent>13", true);
    assertThat(hidden.status).isEqualTo(400);
    assertThat(hidden.text).contains("Unknown field \\\"spent\\\"");
  }

  // ── Actions a view offers ─────────────────────────────────────────────────

  @Test
  void aViewOffersWhatTheTableAllows() throws Exception {
    String path = "/board/query?id%7B2,3,47%7D&$actions=true&$sort=id";
    assertThat(offered(get("board,triage", path)))
        .isEqualTo(
            Map.of(
                2L, List.of("approve", "peek", "close"), 3L, List.of(), 47L,
                List.of("approve", "peek")));
    assertThat(named(get("board,closer", "/board/meta"))).containsExactly("close");
    // (rights for the view, by the same names, are none for the table)
    for (String roles : List.of("board", "board,board-closer", "board,lead")) {
      assertThat(offered(get(roles, path)).values()).as(roles).allMatch(List.of()::equals);
      assertThat(named(get(roles, "/board/meta"))).as(roles).isEmpty();
      assertThat(get(roles, "/board/meta/actions?id=2").json())
          .as(roles)
          .isEqualTo(Map.of("actions", List.of()));
    }
    assertThat(get("triage", "/board/query").status).isEqualTo(403);
    assertThat(get("triage", "/board/meta/actions?id=2"))
        .isEqualTo(get("triage", "/tickets/meta/actions/2"));
  }

  @Test
  void theRowsOfAnActionAreFoundByNoOtherRelationThanThoseOfAQuery() throws Exception {
    String through = "agent=$some(id=2)";
    Answer refused = query("closer-alone,agents", "/tickets/actions/close", through, true);
    assertThat(refused.status).as(refused.text).isEqualTo(403);
    Answer found = query("triage,lead,agents", "/tickets/actions/close", through, true);
    assertThat(found.status).as(found.text).isEqualTo(200);
    assertThat(CALLS).isEmpty();
  }

  @Test
  void aQueryOfAViewRunsWhatTheTableAllows() throws Exception {
    String path = "/board/delegated-actions/close";
    Answer done = query("board,triage", path, "agentId{2,3}&spent<3", false);
    assertThat(done.json())
        .as(done.text)
        .isEqualTo(
            AtJson.parse(
                "{\"matched\":3,\"processed\":2,\"skipped\":[{\"id\":{\"id\":3}}],\"failed\":[]}"));
    assertThat(CALLS).allMatch(call -> !call.contains("3"));
    CALLS.clear();
    assertRefused(query("board", path, "", true));
    assertRefused(query("board,board-closer", path, "", false));
    assertRefused(query("triage", path, "", false));
  }

  // ── Forms ─────────────────────────────────────────────────────────────────

  @Test
  void aFormIsForThoseWhoMayUseIt() throws Exception {
    String path = "/tickets/meta/form/TagForm";
    assertThat(get("tagger", path).status).isEqualTo(403);
    assertThat(get("lead", path).status).isEqualTo(404);
    Answer all = get("lead,tagger,books,tags", path);
    assertThat(all.status).isEqualTo(200);
    assertThat(all.text).contains("\"ref\":{\"field\":\"id\",\"type\":{\"id\":\"Book\"");
    assertThat(all.text).contains("\"ref\":{\"field\":\"code\",\"type\":{\"id\":\"Tag\"");
    Answer some = get("lead,tagger,tags", path);
    assertThat(some.text).contains("\"id\":\"Tag\"").doesNotContain("\"id\":\"Book\"");
  }

  // ── Lists ─────────────────────────────────────────────────────────────────

  @Test
  void aListHasScopesToo() throws Exception {
    assertThat(get("lead", "/levels/query").status).isEqualTo(403);
    assertThat((List<?>) get("levels", "/levels/query").json()).hasSize(2);
    assertThat((List<?>) get("levels", "/levels/query?group=calm").json()).hasSize(1);
    assertThat(get("some-levels", "/levels/query").json())
        .isEqualTo(List.of(Map.of("id", 1L, "name", "Low")));
    assertThat(get("some-levels", "/levels/one/2").status).isEqualTo(404);
    assertThat(get("some-levels", "/levels/query?group=calm").status).isEqualTo(400);
    Answer meta = get("some-levels", "/levels/meta");
    assertThat(object(meta.get("fields")).keySet()).containsExactly("id", "name");
    assertThat(object(meta.get("crud")).keySet()).contains("query", "pages", "one");
  }

  // ── The row an insert stored ──────────────────────────────────────────────

  @Test
  void anInsertShowsTheRowAsItMayBeRead() throws Exception {
    String[] prefer = {"Prefer", "return=representation"};
    String row = "{\"code\":\"%s\",\"title\":\"new\",\"estimate\":1,\"detail\":{},\"items\":[]}";
    Answer blind = send("writer", "/tickets", row.formatted("N-1"), prefer);
    assertThat(blind.status).as(blind.text).isEqualTo(201);
    assertThat(object(blind.json()).keySet()).containsExactly("insertedId");
    Answer read = send("writer,reader-blind", "/tickets", row.formatted("N-2"), prefer);
    assertThat(object(read.get("row"))).containsEntry("title", "new").doesNotContainKey("spent");
    // (it is a row the user may not see)
    Answer other = send("writer,reader2", "/tickets", row.formatted("N-3"), prefer);
    assertThat(object(other.json()).keySet()).containsExactly("insertedId");
  }
}
