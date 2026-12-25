package dev.atscript.workflow.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.Translator;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.workflow.Finish;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.FormInput;
import dev.atscript.workflow.Go;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StateStrategy;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.TableStates;
import dev.atscript.workflow.WorkflowCookie;
import dev.atscript.workflow.WorkflowTrigger;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jackson.autoconfigure.JacksonAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/** Workflows as an app has them: an invitation that is sent by email, and a draft with actions. */
@SpringBootTest(
    properties = {
      "spring.main.banner-mode=off",
      "atscript.workflow.secret=000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"
    })
class WorkflowControllerTest {
  private static final Path DIR = Path.of("../conformance/golden/workflows");
  private static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  public record NameForm(String name, Long count) implements AtModel {
    public static final AtType<NameForm> TYPE =
        new AtType<>(
            NameForm.class,
            GRAPH.type("forms.as", "NameForm"),
            json ->
                new NameForm(
                    (String) map(json).get("name"),
                    map(json).get("count") instanceof Number number ? number.longValue() : null));

    @Override
    public Map<String, Object> toMap() {
      return Map.of("name", name);
    }
  }

  public record DraftForm(Map<String, Object> toMap) implements AtModel {
    public static final AtType<DraftForm> TYPE =
        new AtType<>(
            DraftForm.class, GRAPH.type("forms.as", "DraftForm"), json -> new DraftForm(map(json)));
  }

  public record StateRow(Map<String, Object> toMap) implements AtModel {
    public static final AtType<StateRow> TYPE =
        new AtType<>(StateRow.class, GRAPH.type("forms.as", "StateRow"), json -> new StateRow(map(json)));
  }

  public record RoleRow(Map<String, Object> toMap) implements AtModel {
    public static final AtType<RoleRow> TYPE =
        new AtType<>(RoleRow.class, GRAPH.type("forms.as", "RoleRow"), json -> new RoleRow(map(json)));
  }

  private static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** What an invitation knows. {@code note} is told its client, the rest is not. */
  static class Invite {
    private String note;
    private String name;
    private boolean sent;
    private BigDecimal budget;
    private long account;
    private LocalDate day;
  }

  @AtWorkflows("users")
  static class Invitations {
    private final Rows<RoleRow> roles;

    Invitations(Database database) {
      this.roles = Rows.of(RoleRow.TYPE, database);
    }

    @AtFlow("invite")
    Flow<Invite> invite() {
      return Flow.of(Invite.class).step("ask").step("send").step("accept").step("/drafts/thanks");
    }

    @AtStep("ask")
    @Transactional
    public void ask(@StepInput NameForm form, Invite invite, StepRun<Invite> step) {
      roles.insert(Map.of("id", form.count(), "name", form.name()));
      if (form.name().equals("Fail")) {
        throw new ResponseStatusException(HttpStatus.CONFLICT, "There is one already");
      }
      if (form.name().equals("Taken")) {
        throw step.ask(NameForm.class).error("name", "This name is taken").error("Try another");
      }
      invite.name = form.name();
      invite.note = "for " + form.name();
      invite.budget = new BigDecimal("12345678901234567890.123456789");
      invite.account = Long.MAX_VALUE;
      invite.day = LocalDate.of(2026, 12, 24);
      step.keepIn("held");
    }

    @Transactional
    @AtStep(value = "send", expiresIn = "7d")
    public Pause send(Invite invite) {
      if (invite.sent) {
        return null;
      }
      invite.sent = true;
      roles.insert(Map.of("id", 100, "name", "sent"));
      return Pause.email("ann@example.com", "invite", Map.of("name", invite.name));
    }

    @AtStep("accept")
    void accept(Invite invite, @StepInput NameForm form, StepRun<Invite> step) {
      step.finish(
          Finish.with(List.of(invite.budget, invite.account, invite.day, form))
              .message(Finish.Level.SUCCESS, "Welcome")
              .go(Go.to("/home"))
              .cookie(WorkflowCookie.of("session", "s1", Duration.ofHours(1))));
    }
  }

  @AtWorkflows("drafts")
  static class Drafts {
    @AtFlow("edit")
    Flow<Map<String, Object>> edit() {
      return Flow.of(plain()).step("edit").step("thanks");
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Class<Map<String, Object>> plain() {
      return (Class) Map.class;
    }

    @AtStep("edit")
    void edit(@StepInput FormInput<DraftForm> form, StepRun<Map<String, Object>> step) {
      if ("cancel".equals(form.action())) {
        step.finish(Finish.aborted("cancelled"));
        return;
      }
      step.context().put("draft", form.values());
      if (form.action() != null) {
        throw step.ask(DraftForm.class).error("Saved so far");
      }
      step.finish(Finish.with(form.value().toMap()));
    }

    @AtStep("thanks")
    void thanks() {}
  }

  /** (the same group as another class) */
  @AtWorkflows("drafts")
  static class MoreDrafts {
    @AtStep("more")
    void more() {}
  }

  @RestController
  @RequestMapping("/api/wf")
  static class Forms extends AtWorkflowController {
    Forms() {
      super("users/invite", "drafts/edit");
    }
  }

  @RestController
  @RequestMapping("/api/cookies")
  static class Cookies extends AtWorkflowController {
    Cookies() {
      super("drafts/edit", "users/invite");
    }

    @Override
    protected void configure(WorkflowTrigger.Builder trigger) {
      trigger.tokenCookie(true).restoreAfter(e -> true, 1);
    }
  }

  @SpringBootConfiguration
  @EnableAutoConfiguration
  @ComponentScan(
      useDefaultFilters = false,
      includeFilters =
          @ComponentScan.Filter(
              type = FilterType.ASSIGNABLE_TYPE,
              classes = {
                Invitations.class, Drafts.class, MoreDrafts.class, Forms.class, Cookies.class
              }))
  static class App {
    final List<Outlet.Mail> mails = new ArrayList<>();

    @Bean
    DataSource database() throws IOException {
      Path file = Files.createTempFile("workflows", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("states.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }

    @Bean
    StateStrategy held(Database database) {
      return new HeldStates(new TableStates(StateRow.TYPE, database), Duration.ofDays(1));
    }

    @Bean
    Outlet mail() {
      return Outlet.email(mails::add);
    }

    @Bean
    Translator translator() {
      return Translator.of(
          "en",
          Map.of(
              "de",
              Map.of(
                  "This name is taken", "Der Name ist vergeben",
                  "Your name", "Ihr Name",
                  "Welcome", "Willkommen",
                  "WF_EXPIRED", "Abgelaufen",
                  "UI_WF_REQUEST_FAILED", "Das ging nicht")));
    }
  }

  @Autowired private WebApplicationContext context;
  @Autowired private App app;
  @Autowired private Database database;
  @Autowired private Forms forms;
  private MockMvc mvc;

  @BeforeEach
  void serve() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
    Rows.of(RoleRow.TYPE, database).removeMany(Map.of());
    Rows.of(StateRow.TYPE, database).removeMany(Map.of());
    app.mails.clear();
  }

  private MockHttpServletResponse send(MockHttpServletRequestBuilder request, Object body)
      throws Exception {
    return mvc.perform(
            request.contentType("application/json").content(body instanceof String s ? s : AtJson.write(body)))
        .andReturn()
        .getResponse();
  }

  private Map<String, Object> ask(int status, Object body) throws Exception {
    MockHttpServletResponse got = send(MockMvcRequestBuilders.post("/api/wf"), body);
    String text = got.getContentAsString(StandardCharsets.UTF_8);
    assertThat(got.getStatus()).as(text).isEqualTo(status);
    return map(AtJson.parse(text));
  }

  private static Map<String, Object> form(Object... values) {
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    for (int i = 0; i < values.length; i += 2) {
      out.put((String) values[i], values[i + 1]);
    }
    return Map.of("formData", out);
  }

  private static Map<String, Object> told(Map<String, Object> answer) {
    return map(map(answer.get("inputRequired")).get("context"));
  }

  private long roles() {
    return Rows.of(RoleRow.TYPE, database).count(Map.of());
  }

  @Test
  void anInvitationGoesOnFromTheLinkInItsEmail() throws Exception {
    Map<String, Object> first = ask(201, Map.of("wfid", "users/invite"));
    assertThat(told(first)).isEmpty();
    assertThat((String) first.get("wfs")).startsWith("sealed.");

    Map<String, Object> wrong =
        ask(201, Map.of("wfs", first.get("wfs"), "input", form("name", "A", "count", 1)));
    assertThat(told(wrong)).isEqualTo(Map.of("errors", Map.of("name", "At least three characters")));

    Map<String, Object> taken =
        ask(201, Map.of("wfs", first.get("wfs"), "input", form("name", "Taken", "count", 1)));
    assertThat(told(taken))
        .isEqualTo(Map.of("errors", Map.of("name", "This name is taken", "__form", "Try another")));
    // (it was thrown: what the step had written is taken back)
    assertThat(roles()).isZero();

    Map<String, Object> sent =
        ask(201, Map.of("wfs", first.get("wfs"), "input", form("name", " Ann ", "count", 1)));
    assertThat(sent).isEqualTo(Map.of("sent", true, "outlet", "email"));
    // (this pause was returned: what the step has written stays)
    assertThat(roles()).isEqualTo(2);
    Outlet.Mail mail = app.mails.get(0);
    assertThat(mail.target()).isEqualTo("ann@example.com");
    assertThat(mail.context()).isEqualTo(Map.of("name", "Ann"));
    assertThat(mail.token()).startsWith("held.");
    StateRow row = Rows.of(StateRow.TYPE, database).first(Map.of()).orElseThrow();
    assertThat(((Number) row.toMap().get("expiresAt")).longValue() - System.currentTimeMillis())
        .isBetween(Duration.ofDays(6).toMillis(), Duration.ofDays(7).toMillis());
    assertThat(row.toMap().toString()).doesNotContain(mail.token().substring(5));

    // The link is opened, twice: the token stays the same
    Map<String, Object> opened = ask(201, Map.of("wfs", mail.token()));
    assertThat(told(opened)).isEqualTo(Map.of("note", "for Ann"));
    assertThat(opened.get("wfs")).isEqualTo(mail.token());
    assertThat(ask(201, Map.of("wfs", mail.token()))).isEqualTo(opened);

    MockHttpServletResponse done =
        send(
            MockMvcRequestBuilders.post("/api/wf?wfs=" + mail.token()),
            Map.of("input", form("name", "Annie")));
    assertThat(AtJson.parse(done.getContentAsString(StandardCharsets.UTF_8)))
        .isEqualTo(
            AtJson.parse(
                """
                {"finished":true,"data":["12345678901234567890.123456789","9223372036854775807","2026-12-24",
                {"name":"Annie"}],"message":{"level":"success","text":"Welcome"},
                "next":{"trigger":"immediate","action":{"type":"redirect","target":"/home"}}}"""));
    assertThat(done.getHeader("Set-Cookie"))
        .contains("session=s1", "Max-Age=3600", "HttpOnly", "Secure", "SameSite=Strict");
    assertThat(done.getHeader("Cache-Control")).isEqualTo("no-store");
    assertThat(ask(410, Map.of("wfs", mail.token())).get("code")).isEqualTo("WF_EXPIRED");
  }

  @Test
  void whatAStepRefusesIsAnsweredAsAnywhere() throws Exception {
    MockHttpServletResponse got =
        send(
            MockMvcRequestBuilders.post("/api/wf"),
            Map.of("wfid", "users/invite", "input", form("name", "Fail", "count", 1)));
    assertThat(got.getStatus()).isEqualTo(409);
    assertThat(roles()).isZero();
    assertThat(ask(400, "no JSON").get("code")).isEqualTo("WF_MISSING");
    assertThat(ask(400, "[]").get("code")).isEqualTo("WF_MISSING");
    assertThat(ask(404, Map.of("wfid", "users/none")).get("code")).isEqualTo("WF_NOT_FOUND");
    assertThat(ask(410, Map.of("wfs", "sealed.x")).get("code")).isEqualTo("WF_EXPIRED");
  }

  @Test
  void aFormHasActions() throws Exception {
    Map<String, Object> saved =
        ask(
            201,
            Map.of(
                "wfid", "drafts/edit",
                "input",
                    Map.of(
                        "action", "save",
                        "formData", Map.of("pages", 3, "title", "", "guests", List.of(), "other", 1))));
    assertThat(told(saved)).isEqualTo(Map.of("errors", Map.of("__form", "Saved so far")));
    Map<String, Object> sent =
        ask(
            201,
            Map.of(
                "wfs", saved.get("wfs"),
                "input",
                    form(
                        "title", "A book", "pages", 3, "mail", "a@b.co", "size", "s",
                        "price", "1.5", "nick", "Al", "terms", true,
                        "guests", List.of(Map.of("name", "Ann", "age", 3)),
                        "spot", List.of(1, 2), "contact", "x")));
    assertThat(map(sent.get("data"))).containsEntry("title", "A book");
    assertThat(ask(201, Map.of("wfs", saved.get("wfs"), "input", Map.of("action", "cancel"))))
        .isEqualTo(Map.of("finished", true, "aborted", true, "reason", "cancelled"));
  }

  @Test
  void formsAndErrorsAreInTheLanguageOfTheRequest() throws Exception {
    MockHttpServletResponse got =
        send(
            MockMvcRequestBuilders.post("/api/wf").header("Accept-Language", "de"),
            Map.of("wfid", "users/invite", "input", form("name", "Taken", "count", 1)));
    Map<String, Object> answer = map(AtJson.parse(got.getContentAsString(StandardCharsets.UTF_8)));
    assertThat(told(answer).get("errors"))
        .isEqualTo(Map.of("name", "Der Name ist vergeben", "__form", "Try another"));
    Map<String, Object> type = map(map(answer.get("inputRequired")).get("payload"));
    assertThat(map(type.get("metadata"))).containsEntry("meta.label", "Ihr Name");
    assertThat(type.get("$i18n")).isEqualTo(Map.of("UI_WF_REQUEST_FAILED", "Das ging nicht"));
    assertThat(got.getHeader("Vary")).contains("Accept-Language");
    MockHttpServletResponse expired =
        send(
            MockMvcRequestBuilders.post("/api/wf").header("Accept-Language", "de"),
            Map.of("wfs", "held.none"));
    assertThat(expired.getContentAsString(StandardCharsets.UTF_8)).contains("Abgelaufen");
  }

  @Test
  void theBrowserKeepsTheToken() throws Exception {
    MockHttpServletResponse got =
        send(MockMvcRequestBuilders.post("/api/cookies"), Map.of("wfid", "drafts/edit"));
    assertThat(got.getContentAsString(StandardCharsets.UTF_8)).doesNotContain("wfs");
    Cookie token = got.getCookie("wfs");
    assertThat(token.isHttpOnly() && token.getSecure()).isTrue();
    MockHttpServletResponse done =
        send(
            MockMvcRequestBuilders.post("/api/cookies").cookie(token),
            Map.of("input", Map.of("action", "cancel")));
    assertThat(done.getCookie("wfs").getMaxAge()).isZero();
  }

  /** (a page that is opened again goes on; the page of another workflow starts its own) */
  @Test
  void aCookieIsForTheWorkflowThatWasAskedFor() throws Exception {
    Cookie edit =
        send(MockMvcRequestBuilders.post("/api/cookies"), Map.of("wfid", "drafts/edit")).getCookie("wfs");
    MockHttpServletResponse other =
        send(MockMvcRequestBuilders.post("/api/cookies").cookie(edit), Map.of("wfid", "users/invite"));
    assertThat(other.getCookie("wfs").getValue()).isNotEqualTo(edit.getValue());
    Map<String, Object> cancels = Map.of("action", "cancel");
    // (who names the workflow does not know that it waits: what they send is no answer to its form)
    MockHttpServletResponse again =
        send(
            MockMvcRequestBuilders.post("/api/cookies").cookie(edit),
            Map.of("wfid", "/drafts/edit", "input", cancels));
    assertThat(again.getContentAsString(StandardCharsets.UTF_8)).contains("inputRequired");
    assertThat(again.getCookie("wfs").getMaxAge()).isNotZero();
    MockHttpServletResponse done =
        send(
            MockMvcRequestBuilders.post("/api/cookies").cookie(again.getCookie("wfs")),
            Map.of("input", cancels));
    assertThat(done.getCookie("wfs").getMaxAge()).isZero();
  }

  @Test
  void aFormOfAnotherSiteIsNoRequest() throws Exception {
    String body = AtJson.write(Map.of("wfid", "users/invite"));
    for (String type : List.of("text/plain", "application/x-www-form-urlencoded")) {
      int status =
          mvc.perform(MockMvcRequestBuilders.post("/api/wf").contentType(type).content(body))
              .andReturn()
              .getResponse()
              .getStatus();
      assertThat(status).isEqualTo(415);
    }
  }

  static class User {
    private String email = "ann@example.com";
    private String passwordHash = "$2a$10$HASH";
    private String challenge = "first";
    private String empty;

    public String getEmail() {
      return email;
    }

    public long getAccount() {
      return Long.MAX_VALUE;
    }
  }

  @Test
  void aClientIsToldWhatTheAppShowsAndAContextKeepsEverything() {
    JacksonContexts contexts = new JacksonContexts(new JsonMapper());
    User user = new User();
    user.challenge = null;
    assertThat(contexts.tell(user))
        .isEqualTo(Map.of("email", "ann@example.com", "account", "9223372036854775807"));
    User again = contexts.read(contexts.write(user), User.class);
    assertThat(again.passwordHash).isEqualTo(user.passwordHash);
    assertThat(again.challenge).isNull();
    assertThat(again.empty).isNull();
  }

  @Test
  void theAppStartsOneForSomeoneElse() throws Exception {
    WorkflowTrigger.Minted link = forms.mint("users/invite", new Invite(), Duration.ofMinutes(5));
    assertThat(link.expiresAt() - System.currentTimeMillis()).isBetween(200_000L, 300_000L);
    assertThat(link.token()).startsWith("held.");
    assertThat(ask(201, Map.of("wfs", link.token())).get("inputRequired")).isNotNull();
    assertThat(forms.mint("users/invite", new Invite(), null, "held").token()).startsWith("held.");
  }

  // ── What cannot be meant ──────────────────────────────────────────────────

  @AtWorkflows
  static class DataAction {
    @AtFlow("x")
    Flow<Invite> x() {
      return Flow.of(Invite.class).step("a");
    }

    @AtStep("a")
    void a(@StepInput DraftForm form) {}
  }

  @AtWorkflows
  static class NoStep {
    @AtFlow("x")
    Flow<Invite> x() {
      return Flow.of(Invite.class).step("a").step("b");
    }

    @AtStep("a")
    void a() {}
  }

  @AtWorkflows
  static class OtherContext {
    @AtFlow("x")
    Flow<Invite> x() {
      return Flow.of(Invite.class).step("a");
    }

    @AtStep("a")
    void a(List<String> context) {}
  }

  @RestController
  static class X extends AtWorkflowController {
    X() {
      super("x");
    }
  }

  @RestController
  static class None extends AtWorkflowController {
    None() {
      super();
    }
  }

  private static String failure(String secret, Class<?>... beans) {
    WebApplicationContextRunner app =
        new WebApplicationContextRunner()
            .withConfiguration(
                AutoConfigurations.of(
                    JacksonAutoConfiguration.class,
                    dev.atscript.spring.AtscriptAutoConfiguration.class,
                    WorkflowAutoConfiguration.class))
            .withUserConfiguration(beans);
    String[] out = new String[1];
    (secret == null ? app : app.withPropertyValues("atscript.workflow.secret=" + secret))
        .run(
            started -> {
              Throwable cause = started.getStartupFailure();
              while (cause != null && cause.getCause() != null) {
                cause = cause.getCause();
              }
              out[0] = cause == null ? "started" : cause.getMessage();
            });
    return out[0];
  }

  @Test
  void anAppWithAMistakeDoesNotStart() {
    String secret = "00".repeat(32);
    assertThat(failure(secret, DataAction.class, X.class)).contains("make it a FormInput<DraftForm>");
    assertThat(failure(secret, NoStep.class, X.class)).contains("Nothing does the step \"b\" of \"x\"");
    assertThat(failure(secret, OtherContext.class, X.class)).contains("The step \"a\" works with");
    assertThat(failure(secret, X.class)).contains("There is no workflow \"x\"");
    assertThat(failure("abc", NoStep.class, X.class)).contains("openssl rand -hex 32");
    assertThat(failure(null, NoStep.class, X.class)).contains("atscript.workflow.secret");
    assertThatThrownBy(None::new).hasMessageContaining("names no workflows");
  }
}
