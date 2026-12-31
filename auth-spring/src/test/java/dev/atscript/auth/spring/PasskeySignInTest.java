package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.atscript.AtJson;
import dev.atscript.auth.Passkeys;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.Tokens;
import dev.atscript.auth.Users;
import dev.atscript.db.Database;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.TableStates;
import jakarta.servlet.Filter;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Passkeys in an app; what the forms answer, {@link RecordedSignInTest} compares. */
@SpringBootTest(
    classes = PasskeySignInTest.App.class,
    properties = {
      "spring.main.banner-mode=off",
      "spring.application.name=The App",
      "atscript.workflow.secret=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "atscript.auth.passkeys.rp-id=app.example",
      "atscript.auth.passkeys.origins=https://app.example, https://admin.app.example"
    })
@DirtiesContext
class PasskeySignInTest {
  @Import({SignInTest.Base.class, SignInTest.Auth.class, SignIn.class})
  static class App {
    @Bean
    HeldStates states(Database database) {
      return new HeldStates(new TableStates(SignInTest.AppState.TYPE, database), Duration.ofHours(1));
    }
  }

  /** (with the second factors every app has) */
  static class SignIn extends AtSignIn<SignInTest.AppUser> {
    final List<SignInMessage> sent = new ArrayList<>();
    Runnable meanwhile = () -> {};

    @Override
    protected void deliver(SignInMessage message) {
      sent.add(message);
    }

    @Override
    protected SessionLimit sessionLimit(SignInState state) {
      // (after the passkey was taken, before there is a session)
      meanwhile.run();
      return null;
    }
  }

  private static int made;

  @Autowired private WebApplicationContext context;
  @Autowired private Users<SignInTest.AppUser> users;
  @Autowired private Passkeys<SignInTest.AppUser> passkeys;
  @Autowired private Sessions sessions;
  @Autowired private SignIn app;
  private MockMvc web;
  private String ann;
  private String name;
  private final Map<String, String> jar = new LinkedHashMap<>();
  private final Device phone = Device.make(++made);

  @BeforeEach
  void start() {
    web =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
            .build();
    app.sent.clear();
    app.meanwhile = () -> {};
    name = "ann" + made;
    ann = users.create(name, "right", Map.of("email", name + "@example.com")).id();
    users.activate(ann);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  private Map<String, Object> ask(String where, Map<String, Object> body) throws Exception {
    var request =
        MockMvcRequestBuilders.post("/api/auth/" + where)
            .contentType("application/json")
            .content(AtJson.write(body));
    jar.forEach((cookie, value) -> request.cookie(new Cookie(cookie, value)));
    MockHttpServletResponse response = web.perform(request).andReturn().getResponse();
    for (String line : response.getHeaders("Set-Cookie")) {
      jar.put(line.substring(0, line.indexOf('=')), line.substring(line.indexOf('=') + 1, line.indexOf(';')));
    }
    return map(AtJson.parse(response.getContentAsString(StandardCharsets.UTF_8)));
  }

  private Map<String, Object> send(String where, Map<String, Object> open, Map<String, Object> input)
      throws Exception {
    return ask(where, Map.of("wfs", open.get("wfs"), "input", input));
  }

  private static Map<String, Object> told(Map<String, Object> answer) {
    return map(map(map(answer.get("inputRequired")).get("context")).get("public"));
  }

  private static Map<String, Object> options(Map<String, Object> answer) {
    return map(map(told(answer).get("passkey")).get("options"));
  }

  private static String challenge(Map<String, Object> answer) {
    return (String) options(answer).get("challenge");
  }

  private static Map<String, Object> passkey(String answer) {
    return Map.of("action", "passkey", "formData", Map.of("passkey", answer));
  }

  /** Adds the passkey of the phone in the page of the user, and signs out. */
  private void add() throws Exception {
    Tokens tokens = sessions.start(ann);
    jar.put("aooth_session", tokens.access());
    Map<String, Object> open = ask("add-mfa", Map.of("wfid", "auth/add-mfa/flow"));
    open = send("add-mfa", open, Map.of("formData", Map.of("password", "right")));
    open = send("add-mfa", open, Map.of("formData", Map.of("method", "passkey")));
    assertThat(map(options(open).get("rp"))).isEqualTo(Map.of("id", "app.example", "name", "The App"));
    Map<String, Object> done =
        send(
            "add-mfa",
            open,
            Map.of("action", "passkey", "formData", Map.of("passkey", phone.create(challenge(open)), "name", " My phone ")));
    assertThat(map(done.get("data"))).containsEntry("added", true).containsEntry("method", "passkey");
    jar.clear();
  }

  private String signIn() throws Exception {
    Map<String, Object> open = ask("trigger", Map.of("wfid", "auth/login/flow"));
    assertThat((List<?>) options(open).get("allowCredentials")).isEmpty();
    return AtJson.write(send("trigger", open, passkey(phone.get(challenge(open), ann))));
  }

  @Test
  void aPasskeyIsAddedAndSignsInAlone() throws Exception {
    add();
    assertThat(passkeys.of(ann)).singleElement().satisfies(one -> assertThat(one.name()).isEqualTo("My phone"));
    assertThat(app.sent)
        .singleElement()
        .satisfies(
            one -> {
              assertThat(one.kind()).isEqualTo(SignInMessage.Kind.PASSKEY_ADDED);
              assertThat(one.recipient()).isEqualTo(name + "@example.com");
              assertThat(one.device()).isEqualTo("My phone");
            });
    phone.origin = "https://admin.app.example";
    assertThat(signIn()).contains("\"finished\":true");
    assertThat(jar).containsKey("aooth_session");
    assertThat(passkeys.of(ann).get(0).lastUsedAt()).isPositive();
    assertThat(users.get(ann).lastLogin()).isPositive();
  }

  @Test
  void anAnswerIsGoodOnce() throws Exception {
    add();
    Map<String, Object> open = ask("trigger", Map.of("wfid", "auth/login/flow"));
    Map<String, Object> answer = passkey(phone.get(challenge(open), ann));
    assertThat(send("trigger", open, answer)).containsKey("data");
    // (the form itself may be sent again: nothing was stored for it)
    Map<String, Object> again = send("trigger", open, answer);
    assertThat(again).doesNotContainKey("data");
    assertThat(AtJson.write(again)).contains("This passkey was not accepted. Please try again.");
    assertThat(challenge(again)).isNotEqualTo(challenge(open));
    assertThat(send("trigger", again, passkey(phone.get(challenge(again), ann)))).containsKey("data");
  }

  @Test
  void aPasskeyOfAnotherSiteOrUserIsNone() throws Exception {
    add();
    phone.origin = "https://app.example.evil.example";
    assertThat(signIn()).doesNotContain("finished");
    phone.origin = "https://app.example";
    String bob = users.create("bob" + name, "right", Map.of()).id();
    users.activate(bob);
    Map<String, Object> open = ask("trigger", Map.of("wfid", "auth/login/flow"));
    assertThat(send("trigger", open, passkey(phone.get(challenge(open), bob)))).doesNotContainKey("data");
    assertThat(sessions.of(bob)).isEmpty();
    assertThat(sessions.of(ann)).hasSize(1);
  }

  @Test
  void aSignInEndsWithThePasskeyItIsMadeWith() throws Exception {
    add();
    app.meanwhile = () -> passkeys.remove(ann, phone.id());
    assertThat(signIn()).contains("Please sign in again.").doesNotContain("userId");
    assertThat(jar).doesNotContainKey("aooth_session");
  }

  @Test
  void aPasskeyThatIsRemovedEndsTheOtherSessions() throws Exception {
    add();
    sessions.start(ann);
    jar.put("aooth_session", sessions.start(ann).access());
    Map<String, Object> open = ask("add-mfa", Map.of("wfid", "auth/add-mfa/flow"));
    open = send("add-mfa", open, Map.of("action", "passkey", "formData", Map.of("passkey", phone.get(challenge(open), null))));
    assertThat(map(told(open).get("manage")))
        .containsEntry("passkeys", List.of(Map.of("id", phone.id(), "name", "My phone")));
    open = send("add-mfa", open, Map.of("formData", Map.of("operation", "remove:passkey:" + phone.id())));
    assertThat(sessions.of(ann)).hasSize(3);
    Map<String, Object> done = send("add-mfa", open, Map.of("formData", Map.of("confirmed", "yes")));
    assertThat(map(done.get("data"))).containsEntry("removed", true);
    assertThat(passkeys.of(ann)).isEmpty();
    assertThat(sessions.of(ann)).hasSize(1);
  }

  @Test
  void theStartMayNameWhatToChange() throws Exception {
    add();
    jar.put("aooth_session", sessions.start(ann).access());
    for (String operation : List.of("remove:passkey:" + phone.id(), "remove:passkey:gone")) {
      Map<String, Object> open =
          ask("add-mfa", Map.of("wfid", "auth/add-mfa/flow", "input", Map.of("formData", Map.of("operation", operation))));
      open = send("add-mfa", open, Map.of("action", "passkey", "formData", Map.of("passkey", phone.get(challenge(open), null))));
      boolean gone = operation.endsWith("gone");
      assertThat(open.toString().contains("confirmed")).isEqualTo(!gone);
      assertThat(passkeys.of(ann)).hasSize(1);
      if (gone) {
        open = send("add-mfa", open, Map.of("formData", Map.of("operation", "remove:passkey:" + phone.id())));
        open = send("add-mfa", open, Map.of("formData", Map.of("confirmed", "yes")));
        assertThat(map(open.get("data"))).containsEntry("removed", true);
      }
    }
    assertThat(passkeys.of(ann)).isEmpty();
  }

  @Test
  void aSettingThatCannotWorkIsAnErrorAtTheStart() {
    assertThatThrownBy(() -> new AuthProperties.Passkeys(null, null, List.of("https://a.example")).site("App"))
        .hasMessageContaining("atscript.auth.passkeys.rp-id");
    assertThatThrownBy(() -> new AuthProperties.Passkeys("https://a.example", null, null).site("App"))
        .hasMessageContaining("rpId");
    assertThatThrownBy(() -> new AuthProperties.Passkeys("a.example", null, null).site(""))
        .hasMessageContaining("rpName");
    assertThat(new AuthProperties.Passkeys("a.example", null, null).site("App").origins())
        .containsExactly("https://a.example");
  }
}
