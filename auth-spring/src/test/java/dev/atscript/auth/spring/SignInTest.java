package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.auth.Lockout;
import dev.atscript.auth.PasswordHashes;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.Totp;
import dev.atscript.auth.User;
import dev.atscript.auth.Users;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.StoredState;
import dev.atscript.workflow.SealedStates;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.TableStates;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.WebApplicationContext;

/** What an app makes of the sign-in; what it has from the library, {@link RecordedSignInTest} compares. */
@SpringBootTest(
    classes = SignInTest.App.class,
    properties = {
      "spring.main.banner-mode=off",
      "spring.application.name=The App",
      "atscript.workflow.secret=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "atscript.auth.tokens-in-body=true",
      "atscript.auth.devices.same-address=true",
      "atscript.auth.codes.sent-to-user=3",
      "atscript.auth.codes.resend-after=1ms",
      "atscript.auth.cookie.domain=example.com",
      "atscript.auth.links.login=https://app.example/login",
      "atscript.auth.links.recovery=https://app.example/recover?from=mail#form",
      "atscript.auth.links.invitation=https://app.example/invitation"
    })
@DirtiesContext
class SignInTest {
  private static final Path DIR = Path.of("../conformance/golden/signin");
  private static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));
  private static final String SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  private static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  record AppUser(Map<String, Object> toMap) implements AtModel {
    static final AtType<AppUser> TYPE =
        new AtType<>(AppUser.class, GRAPH.type("signin.as", "AppUser"), row -> new AppUser(map(row)));
  }

  record AppSession(Map<String, Object> toMap) implements AtModel {
    static final AtType<AppSession> TYPE =
        new AtType<>(
            AppSession.class, GRAPH.type("signin.as", "AppSession"), row -> new AppSession(map(row)));
  }

  record AppState(Map<String, Object> toMap) implements AtModel {
    static final AtType<AppState> TYPE =
        new AtType<>(AppState.class, GRAPH.type("signin.as", "AppState"), row -> new AppState(map(row)));
  }

  public record OwnLoginForm(Map<String, Object> toMap) implements AtModel {
    public static final AtType<OwnLoginForm> TYPE =
        new AtType<>(
            OwnLoginForm.class,
            GRAPH.type("signin.as", "OwnLoginForm"),
            row -> new OwnLoginForm(map(row)));
  }

  @EnableAutoConfiguration
  static class Base {
    @Bean
    DataSource database() throws IOException {
      Path file = Files.createTempFile("signin", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("empty.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create()
          .url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE")
          .build();
    }

    @Bean
    Users<AppUser> users(Database database) {
      return Users.of(AppUser.TYPE, database)
          .hashes(PasswordHashes.DEFAULT.withWork(16, 1, 1))
          .lockout(new Lockout(3, Duration.ofMinutes(1)))
          .deviceSecret("x".repeat(32))
          .build();
    }

    @Bean
    Sessions sessions(Database database) {
      return Sessions.in(new TableSessions(AppSession.TYPE, database))
          .refresh(Refresh.sliding(Duration.ofDays(1)))
          .build();
    }
  }

  @Import({Base.class, Auth.class, SignIn.class})
  static class App {
    @Bean
    HeldStates states(Database database) {
      return new HeldStates(new TableStates(AppState.TYPE, database), Duration.ofHours(1));
    }
  }

  @RestController
  @RequestMapping("/api/auth")
  static class Auth extends AtAuthController {}

  static class SignIn extends AtSignIn<AppUser> {
    Factors factors = Factors.none();
    TrustDevices trust = TrustDevices.NO;
    String stepUp;
    boolean welcomes;
    RuntimeException refuses;
    /** Right before the session is made. */
    Runnable meanwhile;
    RecoveryWay recovery = RecoveryWay.CODE;
    boolean inBackground;
    boolean invites;
    boolean takesSignUps;
    boolean signsInRecovered;
    boolean again;
    boolean chooses;
    boolean returnsLinks;
    boolean known;
    RuntimeException sendsNothing;
    final BlockingQueue<Thread> senders = new LinkedBlockingQueue<>();
    final List<SignInMessage> sent = new ArrayList<>();
    final List<String> newUsers = new ArrayList<>();
    Map<String, Object> given = Map.of();
    List<String> roles;

    @Override
    protected void deliver(SignInMessage message) {
      senders.add(Thread.currentThread());
      if (sendsNothing != null) {
        throw sendsNothing;
      }
      sent.add(message);
    }

    @Override
    protected void later(Runnable sending) {
      if (inBackground) {
        super.later(sending);
      } else {
        sending.run();
      }
    }

    @Override
    protected Alternatives alternatives(SignInState state) {
      return new Alternatives(null, null, true);
    }

    @Override
    protected RecoveryWay recovery(SignInState state) {
      return recovery;
    }

    @Override
    protected boolean mayInvite(SignInState state, Session by) {
      return invites;
    }

    @Override
    protected boolean returnsInvitations(SignInState state) {
      return returnsLinks;
    }

    @Override
    protected boolean isKnown(SignInState state, String method, String address) {
      return known;
    }

    @Override
    protected boolean takesSignUps(SignInState state) {
      return takesSignUps;
    }

    @Override
    protected boolean signsInAfterRecovery(SignInState state) {
      return signsInRecovered;
    }

    @Override
    protected boolean invitesAgain(SignInState state, Session by, User<AppUser> invited, boolean same) {
      return again;
    }

    @Override
    protected boolean signsUpWithUsername(SignInState state) {
      return chooses;
    }

    @Override
    protected Map<String, Object> newUser(SignInState state) {
      newUsers.add(state.email() + " is " + state.username());
      return given;
    }

    @Override
    protected boolean choosesUsername(SignInState state) {
      return chooses;
    }

    @Override
    protected List<String> rolesToGive(SignInState state, Session by) {
      return roles == null ? super.rolesToGive(state, by) : roles;
    }

    @Override
    protected Factors factors(SignInState state) {
      return factors;
    }

    @Override
    protected TrustDevices trust(SignInState state) {
      return trust;
    }

    @Override
    protected String stepUp(SignInState state) {
      return stepUp;
    }

    @Override
    protected Map<SignInForm, Class<?>> forms() {
      return Map.of(SignInForm.LOGIN, OwnLoginForm.class);
    }

    @Override
    protected void received(SignInState state, SignInForm form, Map<String, Object> values) {
      if (form == SignInForm.LOGIN) {
        state.app().put("company", values.get("company"));
      }
    }

    @Override
    protected Pause firstLogin(StepRun<SignInState> step) {
      return welcomes && step.input() == null ? step.ask(OwnLoginForm.class) : null;
    }

    @Override
    protected void afterLogin(SignInState state) {
      if (refuses != null) {
        throw refuses;
      }
    }

    @Override
    protected Sessions.Grant session(SignInState state) {
      if (meanwhile != null) {
        meanwhile.run();
      }
      Object company = state.app().get("company");
      return new Sessions.Grant().about("label", company == null ? null : "at " + company);
    }
  }

  @Autowired private WebApplicationContext context;
  @Autowired private Users<AppUser> users;
  @Autowired private Sessions sessions;
  @Autowired private Database database;
  @Autowired private SignIn app;
  private MockMvc web;
  private String ann;
  private String address = "10.0.0.1";
  private final Map<String, String> jar = new LinkedHashMap<>();

  @BeforeEach
  void start() {
    web =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
            .build();
    app.factors = Factors.none();
    app.trust = TrustDevices.NO;
    app.stepUp = null;
    app.welcomes = false;
    app.refuses = null;
    app.meanwhile = null;
    app.recovery = RecoveryWay.CODE;
    app.inBackground = false;
    app.invites = app.takesSignUps = app.signsInRecovered = app.chooses = false;
    app.returnsLinks = app.known = false;
    app.again = true;
    app.sendsNothing = null;
    app.senders.clear();
    app.sent.clear();
    app.newUsers.clear();
    app.given = Map.of();
    app.roles = List.of("editor");
    users.findByHandle("bea@example.com").map(User::id).ifPresent(users::remove);
    users.findByHandle("ann").map(User::id).ifPresent(users::remove);
    ann = users.create("ann", "right", Map.of("email", "ann@example.com")).id();
    users.activate(ann);
    sessions.revokeAll(ann);
  }

  private Map<String, Object> ask(String where, Map<String, Object> body, int status) throws Exception {
    MockHttpServletRequestBuilder request =
        MockMvcRequestBuilders.post("/api/auth/" + where)
            .contentType("application/json")
            .content(AtJson.write(body))
            .with(
                one -> {
                  one.setRemoteAddr(address);
                  return one;
                });
    jar.forEach((name, value) -> request.cookie(new Cookie(name, value)));
    MockHttpServletResponse response = web.perform(request).andReturn().getResponse();
    String text = response.getContentAsString(StandardCharsets.UTF_8);
    assertThat(response.getStatus()).as(text).isEqualTo(status);
    for (String line : response.getHeaders("Set-Cookie")) {
      assertThat(line).contains("Domain=example.com").contains("HttpOnly");
      String pair = line.substring(0, line.indexOf(';'));
      jar.put(pair.substring(0, pair.indexOf('=')), pair.substring(pair.indexOf('=') + 1));
    }
    return map(AtJson.parse(text));
  }

  private Map<String, Object> begin(String where, String flow) throws Exception {
    return ask(where, Map.of("wfid", flow), 201);
  }

  private Map<String, Object> send(String where, Map<String, Object> before, Map<String, Object> form)
      throws Exception {
    return ask(
        where, Map.of("wfs", before.get("wfs"), "input", Map.of("formData", form)), 201);
  }

  private Map<String, Object> login() throws Exception {
    return send(
        "trigger",
        begin("trigger", "auth/login/flow"),
        Map.of("username", "ann", "password", "right"));
  }

  private Map<String, Object> appCode(Map<String, Object> before, String where, long later)
      throws Exception {
    String code = Totp.code(SECRET, Clock.offset(Clock.systemUTC(), Duration.ofSeconds(later)));
    return send(where, before, Map.of("code", code, "rememberDevice", false));
  }

  private static String form(Map<String, Object> answer) {
    assertThat(answer).containsKey("inputRequired");
    return (String) map(map(answer.get("inputRequired")).get("payload")).get("id");
  }

  private static Map<String, Object> told(Map<String, Object> answer) {
    return map(map(map(answer.get("inputRequired")).get("context")).get("public"));
  }

  @Test
  void anAppHasItsOwnFormAndItsOwnSession() throws Exception {
    Map<String, Object> asked = begin("trigger", "auth/login/flow");
    assertThat(form(asked)).isEqualTo("OwnLoginForm");
    Map<String, Object> done =
        send("trigger", asked, Map.of("username", "ann", "password", "right", "company", "Blue"));
    Map<String, Object> data = map(done.get("data"));
    assertThat(data)
        .containsEntry("userId", ann)
        .containsKeys("accessToken", "refreshToken", "accessExpiresAt", "refreshExpiresAt");
    Session session = sessions.look((String) data.get("accessToken")).orElseThrow();
    assertThat(session.userId()).isEqualTo(ann);
    assertThat(sessions.of(ann).get(0).metadata())
        .containsEntry("label", "at Blue")
        .containsEntry("ip", "10.0.0.1");
    assertThat(jar).containsEntry("aooth_session", (String) data.get("accessToken"));
  }

  @Test
  void aFirstLoginMayHaveAFormOfTheApp() throws Exception {
    app.welcomes = true;
    Map<String, Object> asked = login();
    assertThat(form(asked)).isEqualTo("OwnLoginForm");
    assertThat(sessions.of(ann)).isEmpty();
    assertThat(send("trigger", asked, Map.of())).containsKey("data");
    jar.clear();
    assertThat(login()).containsKey("data");
  }

  @Test
  void whatAHookThrowsKeepsTheUserOut() throws Exception {
    app.refuses = new IllegalStateException("no");
    Map<String, Object> asked = begin("trigger", "auth/login/flow");
    assertThatThrownBy(() -> send("trigger", asked, Map.of("username", "ann", "password", "right")))
        .hasRootCauseMessage("no");
    assertThat(sessions.of(ann)).isEmpty();
    assertThat(jar).isEmpty();
    assertThat(users.get(ann).lastLogin()).as("the first time is still to come").isZero();
  }

  /** (in @aooth/auth-moost the browser is enough) */
  @Test
  void aTrustedBrowserIsNotEnoughToShowAFactorAgain() throws Exception {
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    app.factors = Factors.offered("totp");
    app.trust = TrustDevices.ALWAYS;
    assertThat(appCode(login(), "trigger", -30)).containsKey("data");
    assertThat(login()).as("a trusted browser").containsKey("data");
    app.stepUp = "unusual";
    Map<String, Object> asked = login();
    assertThat(form(asked)).isEqualTo("MfaCodeForm");
    assertThat(appCode(asked, "trigger", 0)).containsKey("data");
  }

  @Test
  void aTrustedBrowserKeepsItsAddress() throws Exception {
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    app.factors = Factors.offered("totp");
    app.trust = TrustDevices.ALWAYS;
    appCode(login(), "trigger", 0);
    assertThat(jar).containsKey("aooth_trusted_device");
    assertThat(login()).containsKey("data");
    address = "10.0.0.2";
    assertThat(form(login())).isEqualTo("MfaCodeForm");
  }

  /** (in @aooth/auth-moost the second window goes by the factors there were when it was opened) */
  @Test
  void theLastFactorStaysWithTwoWindowsOpen() throws Exception {
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    users.setDefaultFactor(ann, "totp");
    app.factors = Factors.required("totp", "email");
    appCode(login(), "trigger", -30);
    Map<String, Object> one = appCode(begin("add-mfa", "auth/add-mfa/flow"), "add-mfa", 0);
    Map<String, Object> two = appCode(begin("add-mfa", "auth/add-mfa/flow"), "add-mfa", 30);
    assertThat(form(one)).isEqualTo("ManageMfaForm");
    assertThat(form(two)).isEqualTo("ManageMfaForm");
    one = send("add-mfa", one, Map.of("operation", "remove:email"));
    two = send("add-mfa", two, Map.of("operation", "remove:totp"));
    assertThat(send("add-mfa", one, CLICK)).containsEntry("data", Map.of("removed", true, "method", "email"));
    assertThat(send("add-mfa", two, CLICK))
        .containsEntry("data", Map.of("added", false, "reason", "last-required-factor"));
    assertThat(users.get(ann).factors()).extracting(SecondFactor::name).containsExactly("totp");
  }

  @Test
  void aWorkflowOfAUserIsNoOtherUsers() throws Exception {
    login();
    Map<String, Object> asked = begin("change-password", "auth/change-password/flow");
    String bob =
        users.findByHandle("bob").map(User::id).orElseGet(() -> users.create("bob", "other", Map.of()).id());
    jar.put("aooth_session", sessions.start(bob).access());
    Map<String, Object> body =
        Map.of(
            "wfs", asked.get("wfs"),
            "input",
                Map.of(
                    "formData",
                    Map.of(
                        "currentPassword", "right", "newPassword", "longer99", "confirmPassword",
                        "longer99")));
    assertThat(ask("change-password", body, 403)).containsEntry("code", "AOOTH_SESSION_REQUIRED");
    // (a token for a program is no user at the keyboard)
    jar.put("aooth_session", sessions.start(ann, new Sessions.Grant().kind("pat")).access());
    ask("change-password", Map.of("wfid", "auth/change-password/flow"), 403);
    jar.clear();
    ask("change-password", Map.of("wfid", "auth/change-password/flow"), 401);
    ask("trigger", Map.of("wfid", "auth/change-password/flow"), 403);
  }

  @Test
  void theStateHasNoCodeAndNothingThatIsMadeForTheForm() throws Exception {
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    app.factors = Factors.offered("email");
    Map<String, Object> asked = login();
    assertThat(form(asked)).isEqualTo("PincodeForm");
    assertThat(told(asked)).containsKey("pincode");
    String states =
        AtJson.write(Rows.of(AppState.TYPE, database).find(Map.of()).stream().map(AppState::toMap).toList());
    String code = app.sent.get(0).code();
    assertThat(code).matches("[0-9]{6}");
    assertThat(states).contains(ann).doesNotContain(code).doesNotContain("altActions");
    assertThat(app.sent.get(0).toString()).doesNotContain(code);
    assertThat(send("trigger", asked, Map.of("code", code, "rememberDevice", false))).containsKey("data");
    // (a state is good once)
    ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("formData", Map.of())), 410);
  }

  @Test
  void aUserGetsSoManyMessages() throws Exception {
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    app.factors = Factors.offered("email");
    for (int i = 0; i < 3; i++) {
      login();
      Thread.sleep(2);
    }
    Map<String, Object> asked = begin("trigger", "auth/login/flow");
    Map<String, Object> form = new HashMap<>(Map.of("username", "ann", "password", "right"));
    assertThat(
            ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("formData", form)), 429))
        .containsEntry("code", "AOOTH_CODE_LIMIT_REACHED");
    assertThat(app.sent).hasSize(3);
  }

  // ── Links, and new users ──────────────────────────────────────────────────

  private static final Map<String, Object> SENT = Map.of("sent", true, "outlet", "email");
  private static final Map<String, Object> PASSWORDS =
      Map.of("newPassword", "longer99", "confirmPassword", "longer99", "consents", List.of());

  /** What the button of a form sends that has nothing else. */
  private static final Map<String, Object> CLICK = Map.of("confirmed", "yes");

  private Map<String, Object> askForLink(String name) throws Exception {
    Map<String, Object> asked = begin("trigger", "auth/login/flow");
    asked = ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("action", "magicLink")), 201);
    assertThat(form(asked)).isEqualTo("MagicLinkRequestForm");
    return send("trigger", asked, Map.of("identifier", name));
  }

  /** The state of a link that was sent, as its page has it. */
  private Map<String, Object> link() {
    String link = app.sent.get(app.sent.size() - 1).link();
    return Map.of("wfs", link.substring(link.indexOf("wfs=") + 4).split("#")[0]);
  }

  private Map<String, Object> open(Map<String, Object> link) throws Exception {
    return ask("trigger", link, 201);
  }

  private static String message(Map<String, Object> answer) {
    return (String) map(answer.get("message")).get("text");
  }

  @Test
  void aLinkSignsInWithTheButtonAndOnce() throws Exception {
    users.setVerifiedEmail(ann, "ann@example.com");
    assertThat(askForLink("ann")).isEqualTo(SENT);
    assertThat(app.sent.get(0).kind()).isEqualTo(SignInMessage.Kind.LOGIN_LINK);
    assertThat(app.sent.get(0).toString()).doesNotContain("wfs");
    // (a mail program that looks at the page does not use it up)
    assertThat(form(open(link()))).isEqualTo("MagicLinkConfirmForm");
    assertThat(form(open(link()))).isEqualTo("MagicLinkConfirmForm");
    // (nor does what was sent for another form)
    Map<String, Object> no = Map.of("confirmed", "no");
    for (Map<String, Object> other : List.of(Map.<String, Object>of(), code("123456"), no)) {
      Map<String, Object> again = send("trigger", link(), other);
      assertThat(form(again)).isEqualTo("MagicLinkConfirmForm");
      assertThat(again.toString()).doesNotContain("rror");
    }
    assertThat(sessions.of(ann)).isEmpty();
    assertThat(map(send("trigger", link(), CLICK).get("data"))).containsEntry("userId", ann);
    ask("trigger", link(), 410);
  }

  @Test
  void aLinkIsForTheAddressTheUserHas() throws Exception {
    users.setVerifiedEmail(ann, "ann@example.com");
    askForLink("ann");
    users.setVerifiedEmail(ann, "ann@new.example");
    open(link());
    assertThat(message(send("trigger", link(), CLICK)))
        .isEqualTo("This link is invalid or has expired. Please request a new one.");
    assertThat(sessions.of(ann)).isEmpty();
  }

  /** Where the address was typed it is the name of the account, whatever its verified address. */
  @Test
  void aLinkForAForgottenPasswordIsForTheAddressTheUserHas() throws Exception {
    app.recovery = RecoveryWay.LINK;
    send("trigger", begin("trigger", "auth/recovery/flow"), Map.of("email", "ann@example.com"));
    users.update(ann, Map.of("email", "ann@new.example"));
    open(link());
    assertThat(message(send("trigger", link(), CLICK)))
        .isEqualTo("This link is invalid or has expired. Please request a new one.");
    assertThat(users.get(ann).verifiedEmail()).isNull();
    users.update(ann, Map.of("email", "ann@example.com"));
    users.setVerifiedEmail(ann, "ann@other.example");
    Thread.sleep(5);
    app.sent.clear();
    send("trigger", begin("trigger", "auth/recovery/flow"), Map.of("email", "ann@example.com"));
    open(link());
    assertThat(form(send("trigger", link(), CLICK))).isEqualTo("SetPasswordForm");
  }

  @Test
  void nobodyLearnsWhoHasAnAccount() throws Exception {
    assertThat(askForLink("nobody")).isEqualTo(SENT);
    assertThat(askForLink("ann")).as("without an address that is known").isEqualTo(SENT);
    assertThat(app.senders).isEmpty();
    users.setVerifiedEmail(ann, "ann@example.com");
    app.inBackground = true;
    app.sendsNothing = new IllegalStateException("no server for mail");
    Thread.sleep(5);
    assertThat(askForLink("ann")).as("with an error").isEqualTo(SENT);
    assertThat(app.senders.poll(10, TimeUnit.SECONDS)).isNotNull().isNotSameAs(Thread.currentThread());
  }

  @Test
  void aForgottenPasswordIsResetByLink() throws Exception {
    app.recovery = RecoveryWay.LINK;
    login();
    jar.clear();
    assertThat(send("trigger", begin("trigger", "auth/recovery/flow"), Map.of("email", "ann@example.com")))
        .isEqualTo(SENT);
    assertThat(app.sent.get(0).recipient()).isEqualTo("ann@example.com");
    assertThat(app.sent.get(0).link()).startsWith("https://app.example/recover?from=mail&wfs=").endsWith("#form");
    open(link());
    Map<String, Object> asked = send("trigger", link(), CLICK);
    assertThat(form(asked)).isEqualTo("SetPasswordForm");
    ask("trigger", link(), 410);
    assertThat(sessions.of(ann)).hasSize(1);
    assertThat(message(send("trigger", asked, PASSWORDS))).startsWith("Password updated");
    assertThat(sessions.of(ann)).isEmpty();
    assertThat(users.login("ann", "longer99").user().verifiedEmail()).isEqualTo("ann@example.com");
  }

  /** (in @aooth/auth-moost the code is good no more then) */
  @Test
  void aCodeStaysGoodWhereThereIsNoOtherMethod() throws Exception {
    Map<String, Object> asked =
        send("trigger", begin("trigger", "auth/recovery/flow"), Map.of("email", "ann@example.com"));
    asked =
        ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("action", "useDifferentMethod")), 201);
    assertThat(form(send("trigger", asked, Map.of("code", app.sent.get(0).code(), "rememberDevice", false))))
        .isEqualTo("SetPasswordForm");
    assertThat(app.sent).hasSize(1);
  }

  @Test
  void onlyThoseWhoMayInviteOthers() throws Exception {
    app.invites = true;
    Map<String, Object> start = Map.of("wfid", "auth/invite/start");
    ask("trigger", start, 401);
    // (a token of another kind is asked about as well: the app may refuse it)
    app.invites = false;
    jar.put("aooth_session", sessions.start(ann, new Sessions.Grant().kind("pat")).access());
    assertThat(ask("trigger", start, 403)).containsEntry("code", "AOOTH_INVITE_NOT_ALLOWED");
    app.invites = true;
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> asked = begin("trigger", "auth/invite/start");
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    app.invites = false;
    ask("trigger", start, 403);
    ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("formData", form)), 403);
    assertThat(users.findByHandle("bea@example.com")).isEmpty();
  }

  @Test
  void aFormToInviteIsForWhoHasOpenedIt() throws Exception {
    app.invites = true;
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> asked = begin("trigger", "auth/invite/start");
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    jar.put("aooth_session", sessions.start("carl").access());
    assertThat(ask("trigger", Map.of("wfs", asked.get("wfs"), "input", Map.of("formData", form)), 403))
        .containsEntry("code", "AOOTH_INVITE_NOT_ALLOWED");
    assertThat(users.findByHandle("bea@example.com")).isEmpty();
  }

  private Map<String, Object> invite(Map<String, Object> form, boolean again) throws Exception {
    Map<String, Object> input = again ? Map.of("action", "resend", "formData", form) : Map.of("formData", form);
    return ask("trigger", Map.of("wfs", begin("trigger", "auth/invite/start").get("wfs"), "input", input), 201);
  }

  private Object rolesOfBea() {
    return users.findByHandle("bea@example.com").orElseThrow().row().toMap().get("roles");
  }

  @Test
  void anAppThatOffersNoRolesGivesThemItself() throws Exception {
    app.invites = true;
    app.roles = null;
    app.given = Map.of("roles", List.of("viewer"));
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> admin = Map.of("email", "bea@example.com", "roles", List.of("admin"));
    assertThat(invite(admin, false)).doesNotContainKey("sent");
    assertThat(users.findByHandle("bea@example.com")).isEmpty();
    assertThat(invite(Map.of("email", "bea@example.com"), false)).containsEntry("sent", true);
    // (a page may send the whole row back)
    assertThat(invite(admin, true)).containsEntry("sent", true);
    assertThat(rolesOfBea()).isEqualTo(List.of("viewer"));
  }

  @Test
  void whoMayNotGiveARoleSendsNoInvitationThatHasIt() throws Exception {
    app.invites = true;
    app.given = Map.of("roles", List.of("viewer"));
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> form = Map.of("email", "bea@example.com");
    assertThat(invite(form, false)).containsEntry("sent", true);
    for (List<String> roles : List.of(List.of("editor"), List.<String>of())) {
      app.roles = roles;
      assertThat(invite(form, true)).doesNotContainKey("sent");
      assertThat(invite(form, false)).doesNotContainKey("sent");
    }
    app.roles = List.of("viewer");
    assertThat(invite(form, true)).containsEntry("sent", true);
  }

  /** (whoever invites may have the link, and with it the account) */
  @Test
  void anInvitationWithMoreRolesIsNotSentAgainByAnother() throws Exception {
    app.invites = app.returnsLinks = true;
    app.roles = null;
    app.given = Map.of("roles", List.of("admin"));
    Map<String, Object> form = Map.of("email", "bea@example.com");
    jar.put("aooth_session", sessions.start(ann).access());
    assertThat(invite(form, false)).containsKey("data");
    // (what the app gives depends on who invites)
    for (Map<String, Object> given : List.of(Map.<String, Object>of("roles", List.of("viewer")), Map.<String, Object>of())) {
      app.given = given;
      jar.put("aooth_session", sessions.start("carl").access());
      assertThat(invite(form, true)).doesNotContainKey("data");
      jar.put("aooth_session", sessions.start(ann).access());
      assertThat(invite(form, true)).containsKey("data");
    }
    jar.put("aooth_session", sessions.start("carl").access());
    assertThat(invite(form, false)).doesNotContainKey("data");
    app.given = Map.of("roles", List.of("viewer", "admin"));
    assertThat(invite(form, true)).containsKey("data");
    assertThat(rolesOfBea()).isEqualTo(List.of("admin"));
    app.given = Map.of("roles", List.of("viewer"));
    assertThat(invite(form, false)).containsKey("data");
    assertThat(rolesOfBea()).isEqualTo(List.of("viewer"));
  }

  /** (one that was open while the server got this version) */
  @Test
  void aFormToInviteThatDoesNotSayWhoHasOpenedItIsRefused() throws Exception {
    app.invites = true;
    jar.put("aooth_session", sessions.start(ann).access());
    String token = (String) begin("trigger", "auth/invite/start").get("wfs");
    int dot = token.indexOf('.');
    SealedStates states = new SealedStates("0123456789abcdef".repeat(4), Duration.ofHours(1));
    StoredState state = states.look(token.substring(dot + 1)).state();
    Map<String, Object> context = new LinkedHashMap<>(map(state.context()));
    assertThat(context.remove("inviter")).isEqualTo(ann);
    String old = states.keep(new StoredState(state.flow(), context, state.indexes(), state.meta()), 0, null);
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    assertThat(
            ask(
                "trigger",
                Map.of("wfs", token.substring(0, dot + 1) + old, "input", Map.of("formData", form)),
                403))
        .containsEntry("code", "AOOTH_INVITE_NOT_ALLOWED");
  }

  /** (whoever invites has the link then: the address is not theirs to vouch for) */
  @Test
  void aLinkThatIsHandedOverConfirmsNoAddress() throws Exception {
    app.invites = app.returnsLinks = app.known = true;
    app.factors = Factors.required("email");
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    String link = (String) map(send("trigger", begin("trigger", "auth/invite/start"), form).get("data")).get("inviteLink");
    jar.clear();
    Map<String, Object> asked = open(Map.of("wfs", link.substring(link.indexOf("wfs=") + 4)));
    asked = send("trigger", asked, PASSWORDS);
    assertThat(form(asked)).isEqualTo("EnrollAddressForm");
    asked = send("trigger", asked, Map.of("address", "bea@example.com"));
    assertThat(form(asked)).isEqualTo("EnrollConfirmForm");
    assertThat(users.findByHandle("bea@example.com").orElseThrow().hasFactor()).isFalse();
  }

  @Test
  void aFactorTheAppInsistsOnCannotBeSkipped() throws Exception {
    app.factors = Factors.offered("email", "totp");
    Map<String, Object> skip = Map.of("action", "skip");
    Map<String, Object> asked = login();
    assertThat(told(asked).get("mfaEnroll").toString()).contains("optional");
    assertThat(resend(asked, skip, 201)).containsKey("data");
    jar.clear();
    app.stepUp = "unusual";
    asked = resend(login(), skip, 201);
    assertThat(form(asked)).isEqualTo("EnrollPickMethodForm");
    assertThat(told(asked).get("mfaEnroll").toString()).contains("required");
    asked = resend(asked, skip, 201);
    assertThat(asked).doesNotContainKey("data");
  }

  @Test
  void whatAFormDoesNotShowMayBeLeftOut() throws Exception {
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    app.factors = Factors.offered("totp");
    assertThat(send("trigger", login(), Map.of("code", Totp.code(SECRET, Clock.systemUTC())))).containsKey("data");
    // (what it shows needs an answer)
    app.trust = TrustDevices.ASK;
    jar.clear();
    Map<String, Object> asked = login();
    String code = Totp.code(SECRET, Clock.offset(Clock.systemUTC(), Duration.ofSeconds(30)));
    assertThat(send("trigger", asked, Map.of("code", code))).doesNotContainKey("data");
  }

  /** Whoever ends an account ends its sessions, and cannot see the one that is made a moment later. */
  @Test
  void anAccountThatIsEndedMeanwhileGetsNoSession() throws Exception {
    List<Runnable> ways =
        List.of(
            () -> users.deactivate(ann),
            () -> users.lock(ann, "left the company", null),
            () -> users.remove(ann));
    for (Runnable way : ways) {
      app.meanwhile =
          () -> {
            way.run();
            sessions.revokeAll(ann);
          };
      Map<String, Object> refused =
          ask(
              "trigger",
              Map.of(
                  "wfs", begin("trigger", "auth/login/flow").get("wfs"),
                  "input", Map.of("formData", Map.of("username", "ann", "password", "right"))),
              410);
      assertThat(refused).containsEntry("code", "SIGN_IN_AGAIN");
      assertThat(sessions.of(ann)).isEmpty();
      assertThat(jar).doesNotContainKey("aooth_session");
      app.meanwhile = null;
      if (users.find(ann).isPresent()) {
        users.activate(ann);
        users.unlock(ann);
      }
    }
  }

  @Test
  void someoneInvitedSignsIn() throws Exception {
    app.invites = true;
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    assertThat(send("trigger", begin("trigger", "auth/invite/start"), form))
        .isEqualTo(Map.of("sent", true, "outlet", "invite"));
    User<AppUser> bea = users.findByHandle("bea@example.com").orElseThrow();
    assertThat(bea.invitedBy()).isEqualTo(ann);
    assertThat(bea.row().toMap()).containsEntry("roles", List.of("editor"));
    assertThatThrownBy(() -> users.checkCanSignIn(bea.id())).hasMessage("Account is not active");
    jar.clear();
    Map<String, Object> link = link();
    Map<String, Object> asked = open(link);
    assertThat(told(asked)).doesNotContainKey("admin");
    assertThat(afterwards(bea.id(), 404)).containsEntry("code", "INVITE_NOT_FOUND");
    assertThat(map(send("trigger", asked, PASSWORDS).get("data"))).containsEntry("userId", bea.id());
    assertThat(users.login("bea@example.com", "longer99").user().verifiedEmail())
        .isEqualTo("bea@example.com");
    ask("trigger", link, 410);
    Map<String, Object> told = afterwards(bea.id(), 200);
    assertThat(message(told)).isEqualTo("This invite was already accepted.");
    assertThat(map(map(map(told.get("next")).get("primary")).get("action"))).containsEntry("target", "/login");
    afterwards("nobody", 404);
    afterwards(null, 400);
  }

  private Map<String, Object> afterwards(String uid, int status) throws Exception {
    MockHttpServletRequestBuilder request = MockMvcRequestBuilders.get("/api/auth/invite/post-redemption");
    MockHttpServletResponse response =
        web.perform(uid == null ? request : request.param("uid", uid)).andReturn().getResponse();
    assertThat(response.getStatus()).isEqualTo(status);
    return map(AtJson.parse(response.getContentAsString(StandardCharsets.UTF_8)));
  }

  // ── What someone tries who should not get in ──────────────────────────────

  private Map<String, Object> resend(Map<String, Object> asked, Map<String, Object> form, int status)
      throws Exception {
    return ask("trigger", Map.of("wfs", asked.get("wfs"), "input", form), status);
  }

  private Map<String, Object> recover() throws Exception {
    return send("trigger", begin("trigger", "auth/recovery/flow"), Map.of("email", "ann@example.com"));
  }

  private static Map<String, Object> code(String code) {
    return Map.of("code", code, "rememberDevice", false);
  }

  /** (someone sends the user their own link to the form for the code) */
  @Test
  void whoStartsAWorkflowDoesNotGoOnWithACodeOfTheUser() throws Exception {
    Map<String, Object> started = recover();
    Map<String, Object> next = send("trigger", started, code(app.sent.get(0).code()));
    assertThat(form(next)).isEqualTo("SetPasswordForm");
    assertThat(next.get("wfs")).isNotEqualTo(started.get("wfs"));
    resend(started, Map.of("formData", PASSWORDS), 410);
    assertThat(message(send("trigger", next, PASSWORDS))).startsWith("Password updated");
    // The same with a password and a second factor
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    app.factors = Factors.offered("totp");
    app.welcomes = true;
    started = send("trigger", begin("trigger", "auth/login/flow"), Map.of("username", "ann", "password", "longer99"));
    next = appCode(started, "trigger", 0);
    assertThat(form(next)).isEqualTo("OwnLoginForm");
    resend(started, Map.of("formData", Map.of()), 410);
    assertThat(send("trigger", next, Map.of())).containsKey("data");
  }

  /** The user takes it off the account because someone else has it, who is about to sign in. */
  @Test
  void aSignInEndsWithTheFactorItHasShown() throws Exception {
    app.factors = Factors.offered("totp", "email");
    app.welcomes = true;
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    Map<String, Object> open = appCode(login(), "trigger", -30);
    assertThat(form(open)).isEqualTo("OwnLoginForm");
    // (another one next to it says nothing)
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    Map<String, Object> done = send("trigger", open, Map.of());
    assertThat(done).containsKey("data");
    users.recordLogin(ann, false);
    sessions.revokeAll(ann);
    users.remove(ann);
    ann = users.create("ann", "right", Map.of("email", "ann@example.com")).id();
    users.activate(ann);
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    open = appCode(login(), "trigger", 0);
    users.addFactor(ann, new SecondFactor("totp", true, "MFRGGZDFMZTWQ2LKMFRGGZDFMZTWQ2LK"));
    done = send("trigger", open, Map.of());
    assertThat(done).doesNotContainKey("data");
    assertThat(message(done)).contains("sign in again");
    assertThat(sessions.of(ann)).isEmpty();
  }

  /** A server with TypeScript on the same table lets nobody in there with the password alone. */
  @Test
  void aPasskeyIsAFactorThatCannotBeShownHere() throws Exception {
    app.factors = Factors.offered("totp", "email");
    Rows.of(AppUser.TYPE, database)
        .updateMany(
            Map.of("id", ann),
            Map.of(
                "passkeys",
                List.of(
                    Map.of(
                        "id", "k1", "publicKey", "x", "alg", -7, "signCount", 0, "backedUp", true,
                        "name", "Phone", "createdAt", 1))));
    assertThat(users.check("ann", "right", users.lockout()).factorDue()).isTrue();
    Map<String, Object> begun = begin("trigger", "auth/login/flow");
    Map<String, Object> form = Map.of("username", "ann", "password", "right");
    ask("trigger", Map.of("wfs", begun.get("wfs"), "input", Map.of("formData", form)), 403);
    assertThat(sessions.of(ann)).isEmpty();
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    assertThat(appCode(login(), "trigger", 0)).containsKey("data");
  }

  @Test
  void anAppThatOffersPasskeysNamesItsDomain() {
    app.factors = Factors.offered("passkey");
    assertThatThrownBy(this::login).rootCause().hasMessageContaining("atscript.auth.passkeys.rp-id");
  }

  @Test
  void aSignInThatSkippedAFactorEndsWhenThereIsOne() throws Exception {
    app.factors = Factors.offered("totp", "email");
    app.welcomes = true;
    Map<String, Object> open = resend(login(), Map.of("action", "skip"), 201);
    assertThat(form(open)).isEqualTo("OwnLoginForm");
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    assertThat(send("trigger", open, Map.of())).doesNotContainKey("data");
    assertThat(sessions.of(ann)).isEmpty();
  }

  @Test
  void aSignInIsNotLeftOpenForEver() throws Exception {
    app.factors = Factors.offered("totp", "email");
    app.welcomes = true;
    Map<String, Object> open = login();
    Object end = end();
    assertThat(((Number) end).longValue() - System.currentTimeMillis())
        .isBetween(Duration.ofHours(23).toMillis(), Duration.ofDays(1).toMillis());
    resend(open, Map.of("action", "skip"), 201);
    assertThat(end()).isEqualTo(end);
  }

  /** (each test has a user of its own) */
  private Object end() {
    return Rows.of(AppState.TYPE, database).find(Map.of()).stream()
        .map(row -> map(map(row.toMap().get("state")).get("context")))
        .filter(state -> ann.equals(state.get("userId")))
        .map(state -> state.get("expiresBy"))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void aLockHoldsForWhoHasANewPassword() throws Exception {
    app.signsInRecovered = true;
    users.recordLogin(ann, false);
    users.lock(ann, "because", Duration.ofDays(30));
    Map<String, Object> asked = send("trigger", recover(), code(app.sent.get(0).code()));
    assertThat(send("trigger", asked, PASSWORDS)).doesNotContainKey("data");
    assertThat(sessions.of(ann)).isEmpty();
    users.unlock(ann);
    Thread.sleep(5);
    asked = send("trigger", recover(), code(app.sent.get(1).code()));
    asked =
        send(
            "trigger", asked,
            Map.of("newPassword", "longer 100", "confirmPassword", "longer 100", "consents", List.of()));
    assertThat(asked).containsKey("data");
  }

  @Test
  void theFirstFactorNeedsThePassword() throws Exception {
    app.factors = Factors.offered("email");
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> asked = begin("add-mfa", "auth/add-mfa/flow");
    assertThat(form(asked)).isEqualTo("PasswordReauthForm");
    asked = send("add-mfa", asked, Map.of("password", "wrong"));
    assertThat(form(asked)).isEqualTo("PasswordReauthForm");
    asked = send("add-mfa", asked, Map.of("password", "right"));
    assertThat(form(asked)).isEqualTo("EnrollAddressForm");
    asked = send("add-mfa", asked, Map.of("address", "ann@example.com"));
    assertThat(send("add-mfa", asked, Map.of("code", app.sent.get(0).code())))
        .containsEntry("data", Map.of("added", true, "method", "email"));
  }

  /** (for @aooth/auth-moost the app has to keep the address itself) */
  @Test
  void whoSignsUpWithANameSignsInWithTheirAddressToo() throws Exception {
    app.takesSignUps = app.chooses = true;
    Map<String, Object> asked = begin("trigger", "auth/signup/flow");
    assertThat(form(asked)).isEqualTo("SignupUsernameForm");
    asked = send("trigger", asked, Map.of("email", "bea@example.com", "username", " bea "));
    asked = send("trigger", asked, code(app.sent.get(0).code()));
    send("trigger", asked, PASSWORDS);
    assertThat(app.newUsers).containsExactly("bea@example.com is bea");
    User<AppUser> bea = users.findByHandle("bea@example.com").orElseThrow();
    assertThat(bea.username()).isEqualTo("bea");
    assertThat(bea.active()).isTrue();
    assertThat(users.emailOf(bea)).isEqualTo("bea@example.com");
  }

  @Test
  void aFactorThatIsNeededIsSetUpByNewUsersToo() throws Exception {
    app.takesSignUps = true;
    app.signsInRecovered = true;
    app.factors = Factors.required("totp");
    Map<String, Object> asked =
        send("trigger", begin("trigger", "auth/signup/flow"), Map.of("email", "bea@example.com"));
    asked = send("trigger", asked, code(app.sent.get(0).code()));
    asked = send("trigger", asked, PASSWORDS);
    assertThat(asked).doesNotContainKey("data");
    assertThat(asked.toString()).contains("/login");
    String bea = users.findByHandle("bea@example.com").orElseThrow().id();
    assertThat(sessions.of(bea)).isEmpty();
    // (the factor is set up at the first sign-in)
    jar.clear();
    asked =
        send(
            "trigger",
            begin("trigger", "auth/login/flow"),
            Map.of("username", "bea@example.com", "password", PASSWORDS.get("newPassword")));
    assertThat(form(asked)).isEqualTo("EnrollTotpQrForm");
    assertThat(sessions.of(bea)).isEmpty();
    String secret = (String) map(told(asked).get("mfaEnroll")).get("secret");
    asked = send("trigger", asked, Map.of());
    assertThat(send("trigger", asked, Map.of("code", Totp.code(secret, Clock.systemUTC())))).containsKey("data");
    // (and who has a new password goes to the form that asks for one)
    users.recordLogin(ann, false);
    asked = send("trigger", recover(), code(app.sent.get(1).code()));
    assertThat(send("trigger", asked, PASSWORDS)).doesNotContainKey("data");
    assertThat(sessions.of(ann)).isEmpty();
  }

  @Test
  void anAppKeepsInvitationsOfOthersApart() throws Exception {
    app.invites = true;
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of("editor"));
    send("trigger", begin("trigger", "auth/invite/start"), form);
    app.again = false;
    Map<String, Object> asked = begin("trigger", "auth/invite/start");
    asked = resend(asked, Map.of("action", "resend", "formData", form), 201);
    assertThat(form(asked)).isEqualTo("InviteForm");
    assertThat(form(send("trigger", asked, form))).isEqualTo("InviteForm");
    assertThat(app.sent).hasSize(1);
    assertThat(form(open(link()))).as("the first link").isEqualTo("SetPasswordForm");
  }

  @Test
  void aLockTellsNobodyWhoHasAnAccount() throws Exception {
    List<Object> answers = new ArrayList<>();
    for (String name : List.of("ann", "nobody" + System.nanoTime())) {
      Map<String, Object> asked = begin("trigger", "auth/login/flow");
      for (int i = 0; i < 3; i++) {
        asked = send("trigger", asked, Map.of("username", " " + name, "password", "wrong"));
      }
      asked = send("trigger", asked, Map.of("username", name, "password", "wrong"));
      answers.add(map(map(asked.get("inputRequired")).get("context")).get("errors"));
    }
    assertThat(answers.get(0)).isEqualTo(answers.get(1));
    assertThat(answers.get(0).toString()).contains("locked");
    assertThat(login()).as("the right password").containsKey("data");
    // (who was locked by an administrator is told so at once, and not that the password is wrong)
    users.lock(ann, "because", null);
    Map<String, Object> asked = login();
    assertThat(map(map(asked.get("inputRequired")).get("context")).get("errors")).isEqualTo(answers.get(0));
    assertThat(sessions.of(ann)).hasSize(1);
  }

  @Test
  void aCodeThatWasNotSentIsNotAsked() throws Exception {
    recover();
    app.sent.clear();
    AuthProperties set = context.getBean(AuthProperties.class);
    SignInCodes codes =
        new SignInCodes(set.codes(), new MemoryCounters(Clock.systemUTC(), 100), Clock.systemUTC(), "x");
    SignInState state = new SignInState();
    String code = codes.make(state, "ann", false);
    assertThat(codes.check(state, code, "ann", "t", "")).isEqualTo(SignInCodes.Wrong.INVALID);
    assertThat(codes.check(state, SignInCodes.NONE, "ann", "t", "")).isEqualTo(SignInCodes.Wrong.INVALID);
    code = codes.make(state, "ann", true);
    assertThat(codes.check(state, code, "ann", "t", "")).isNull();
  }

  @Test
  void aUserTriesAgainWhenAMessageWasNotSent() throws Exception {
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    app.factors = Factors.offered("email");
    app.sendsNothing = new IllegalStateException("no server for mail");
    Map<String, Object> asked = begin("trigger", "auth/login/flow");
    Map<String, Object> form = Map.of("username", "ann", "password", "right");
    Map<String, Object> waits = send("trigger", asked, form);
    assertThat(form(waits)).isEqualTo("PincodeForm");
    assertThat(map(told(waits).get("pincode"))).containsEntry("notSent", true);
    app.sendsNothing = null;
    Thread.sleep(5);
    waits = resend(waits, Map.of("action", "resend"), 201);
    assertThat(map(told(waits).get("pincode"))).doesNotContainKey("notSent");
    assertThat(send("trigger", waits, code(app.sent.get(0).code()))).containsKey("data");
    // (what else fails leaves the form as it was)
    app.refuses = new IllegalStateException("not now");
    Map<String, Object> again = login();
    Thread.sleep(5);
    assertThatThrownBy(() -> send("trigger", again, code(app.sent.get(1).code()))).hasRootCauseMessage("not now");
    app.refuses = null;
    assertThat(form(resend(again, Map.of("formData", code("000000")), 201))).isEqualTo("PincodeForm");
  }

  @Test
  void theFactorToAskForFirstIsChangedOnceItIsShown() throws Exception {
    users.addFactor(ann, new SecondFactor("totp", true, SECRET));
    users.addFactor(ann, new SecondFactor("email", true, "ann@example.com"));
    app.factors = Factors.offered("email", "totp");
    Map<String, Object> asked = login();
    assertThat(form(asked)).isEqualTo("Select2faForm");
    asked = send("trigger", asked, Map.of("methodName", "totp", "saveAsDefault", true));
    assertThat(users.get(ann).defaultFactor()).isNotEqualTo("totp");
    appCode(asked, "trigger", 0);
    assertThat(users.get(ann).defaultFactor()).isEqualTo("totp");
  }

  @Test
  void whoChoosesANameKeepsTheAddress() throws Exception {
    app.invites = app.chooses = true;
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> form = Map.of("email", "bea@example.com", "roles", List.of());
    send("trigger", begin("trigger", "auth/invite/start"), form);
    Map<String, Object> asked = send("trigger", open(link()), Map.of("username", "bea"));
    send("trigger", asked, PASSWORDS);
    assertThat(users.login("bea", "longer99").user().id())
        .isEqualTo(users.findByHandle("bea@example.com").orElseThrow().id());
  }

  /** (when the app does not say otherwise) */
  @Test
  void nobodySignsUp() throws Exception {
    assertThat(message(begin("trigger", "auth/signup/flow"))).isNotEmpty();
  }

  @Test
  void aPageMayHaveParametersAndAnAnchor() {
    assertThat(SignInFlows.with("/r", "username", "a b&c")).isEqualTo("/r?username=a%20b%26c");
    assertThat(SignInFlows.with("/r?a=1#top", "username", "bob")).isEqualTo("/r?a=1&username=bob#top");
  }

  // ── An app that is not complete ───────────────────────────────────────────

  @Import({Base.class, Auth.class})
  static class WithoutSignIn {}

  @Import({Base.class, Auth.class, SignIn.class})
  static class WithoutStates {}

  @Import({Base.class, Auth.class, WithoutAButton.SignIn.class})
  static class WithoutAButton {
    static class SignIn extends SignInTest.SignIn {
      @Override
      protected Map<SignInForm, Class<?>> forms() {
        return Map.of(SignInForm.LINK_OPENED, OwnLoginForm.class);
      }
    }

    @Bean
    HeldStates states(Database database) {
      return new HeldStates(new TableStates(AppState.TYPE, database), Duration.ofHours(1));
    }
  }

  private static org.springframework.context.ConfigurableApplicationContext run(
      Class<?> app, String... properties) {
    List<String> all = new ArrayList<>(List.of(properties));
    all.addAll(List.of("server.port=0", "spring.main.banner-mode=off", "logging.level.root=off"));
    return new SpringApplicationBuilder(app).properties(all.toArray(new String[0])).run();
  }

  @Test
  void whatIsMissingIsSaidAtTheStart() throws Exception {
    assertThatThrownBy(() -> run(App.class)).hasRootCauseMessage(
        "Signing in needs a secret: set atscript.workflow.secret to what `openssl rand -hex 32` gives");
    assertThatThrownBy(() -> run(WithoutStates.class, "atscript.workflow.secret=" + "0123456789abcdef".repeat(4)))
        .hasMessageContaining("HeldStates");
    assertThatThrownBy(() -> run(WithoutAButton.class, "atscript.workflow.secret=" + "0123456789abcdef".repeat(4)))
        .hasStackTraceContaining("The form for LINK_OPENED does not say that the user has clicked");
    try (var context = run(WithoutSignIn.class)) {
      MockMvc web =
          MockMvcBuilders.webAppContextSetup((WebApplicationContext) context)
              .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
              .build();
      assertThat(
              web.perform(
                      MockMvcRequestBuilders.post("/api/auth/trigger")
                          .contentType("application/json")
                          .content("{}"))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .isEqualTo(404);
    }
  }
}
