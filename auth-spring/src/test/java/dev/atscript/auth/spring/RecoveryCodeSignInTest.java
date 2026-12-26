package dev.atscript.auth.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.AtJson;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Totp;
import dev.atscript.auth.Users;
import jakarta.servlet.Filter;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** Recovery codes in an app; what the forms answer, {@link RecordedSignInTest} compares. */
@SpringBootTest(
    classes = PasskeySignInTest.App.class,
    properties = {
      "spring.main.banner-mode=off",
      "spring.application.name=The App",
      "atscript.workflow.secret=0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
      "atscript.auth.recovery-codes=true"
    })
@DirtiesContext
class RecoveryCodeSignInTest {
  private static int made;

  @Autowired private WebApplicationContext context;
  @Autowired private Users<SignInTest.AppUser> users;
  @Autowired private RecoveryCodes<SignInTest.AppUser> codes;
  @Autowired private PasskeySignInTest.SignIn app;
  private MockMvc web;
  private String name;
  private String ann;

  @BeforeEach
  void start() {
    web =
        MockMvcBuilders.webAppContextSetup(context)
            .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
            .build();
    app.sent.clear();
    name = "bea" + ++made;
    ann = users.create(name, "right", Map.of("email", name + "@example.com")).id();
    users.activate(ann);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  private Map<String, Object> ask(Map<String, Object> body) throws Exception {
    return map(
        AtJson.parse(
            web.perform(
                    MockMvcRequestBuilders.post("/api/auth/trigger")
                        .contentType("application/json")
                        .content(AtJson.write(body)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8)));
  }

  private Map<String, Object> send(Map<String, Object> open, Map<String, Object> input) throws Exception {
    return ask(Map.of("wfs", open.get("wfs"), "input", input));
  }

  private Map<String, Object> form(Map<String, Object> open, Object... entries) throws Exception {
    Map<String, Object> out = new java.util.LinkedHashMap<>();
    for (int i = 0; i < entries.length; i += 2) {
      out.put((String) entries[i], entries[i + 1]);
    }
    return send(open, Map.of("formData", out));
  }

  private Map<String, Object> password() throws Exception {
    return form(ask(Map.of("wfid", "auth/login/flow")), "username", name, "password", "right");
  }

  private static Map<String, Object> told(Map<String, Object> answer) {
    assertThat(answer).containsKey("inputRequired");
    return map(map(map(answer.get("inputRequired")).get("context")).get("public"));
  }

  /** (there is nothing they could stand in for) */
  @Test
  void nobodyWhoSkipsTheSecondFactorIsShownCodes() throws Exception {
    Map<String, Object> address = form(password(), "method", "sms");
    Map<String, Object> done = send(address, Map.of("action", "skip"));
    assertThat(done).containsEntry("finished", true);
    assertThat(users.get(ann).recoveryCodes()).isZero();
  }

  @Test
  void codesComeWithTheFirstFactorAndStandInForIt() throws Exception {
    Map<String, Object> qr = form(password(), "method", "totp");
    String secret = (String) map(told(qr).get("mfaEnroll")).get("secret");
    Map<String, Object> list = form(form(qr), "code", Totp.code(secret, Clock.systemUTC()));
    List<?> shown = (List<?>) map(told(list).get("recoveryCodes")).get("list");
    assertThat(shown).hasSize(RecoveryCodes.COUNT);
    // (none is good before the user has clicked)
    assertThat(users.get(ann).recoveryCodes()).isZero();
    assertThat(form(list, "confirmed", "yes")).containsEntry("finished", true);
    assertThat(codes.left(ann)).isEqualTo(RecoveryCodes.COUNT);
    assertThat(app.sent).isEmpty();

    Map<String, Object> asks = send(password(), Map.of("action", "useRecoveryCode"));
    assertThat(form(asks, "code", shown.get(0))).containsEntry("finished", true);
    assertThat(app.sent).extracting(SignInMessage::kind).containsExactly(SignInMessage.Kind.RECOVERY_CODE_USED);
    assertThat(app.sent.get(0).left()).isEqualTo(RecoveryCodes.COUNT - 1);

    Map<String, Object> again = form(send(password(), Map.of("action", "useRecoveryCode")), "code", shown.get(0));
    assertThat(map(map(again.get("inputRequired")).get("context")).toString()).contains("Invalid");

    users.removeFactor(ann, SecondFactor.TOTP);
    assertThat(codes.left(ann)).isZero();
  }
}
