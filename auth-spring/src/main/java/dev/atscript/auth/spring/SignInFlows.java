package dev.atscript.auth.spring;

import dev.atscript.AtDef;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.Messages;
import dev.atscript.auth.Device;
import dev.atscript.auth.Lockout;
import dev.atscript.auth.Passkey;
import dev.atscript.auth.PasskeyChallenge;
import dev.atscript.auth.PasskeyRequest;
import dev.atscript.auth.PasskeySignIn;
import dev.atscript.auth.Passkeys;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.SignIn;
import dev.atscript.auth.Tokens;
import dev.atscript.auth.Totp;
import dev.atscript.auth.User;
import dev.atscript.auth.UserException;
import dev.atscript.auth.Users;
import dev.atscript.db.RequestException;
import dev.atscript.db.Translation;
import dev.atscript.spring.Translating;
import dev.atscript.workflow.Finish;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.FormInput;
import dev.atscript.workflow.Go;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepHandler;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.WorkflowCookie;
import dev.atscript.workflow.Workflows;
import dev.atscript.workflow.spring.WorkflowSupport;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.util.WebUtils;

/** The steps of the workflows of an {@link AtSignIn}. */
final class SignInFlows<T extends AtModel> {
  private static final String EMAIL = SecondFactor.EMAIL;
  private static final String SMS = SecondFactor.SMS;
  private static final String TOTP = SecondFactor.TOTP;
  private static final String PASSKEY = Passkeys.FACTOR;

  /** What the menu of second factors has besides them. */
  private static final String NEW_CODES = "recovery-codes";

  /** "Not now" to the offer to add a passkey: this browser is not asked again for a while. */
  private static final String NOT_NOW = "aooth_passkey_offer";

  private static final Duration NOT_NOW_FOR = Duration.ofDays(30);

  /** (as many as nobody needs: a policy that never is content would go on for ever) */
  private static final int ROUNDS = 20;

  /** How long tries with a name are remembered that has no account. */
  private static final Duration TRIED = Duration.ofDays(30);

  /** How long a sign-in may be left open after the first proof. */
  private static final Duration OPEN = Duration.ofDays(1);

  /** Where there is no rule for passwords at all. */
  private static final int MIN_LENGTH = 8;

  private static final Map<String, String> MESSAGES = messages();
  private static final Logger LOG = LoggerFactory.getLogger(AtSignIn.class);

  private final AtSignIn<T> app;
  final Users<T> users;
  private final Sessions sessions;
  private final SessionCookies cookies;
  private final AuthProperties set;
  private final Counters counters;

  /** Null where the app has none. */
  private final Passkeys<T> passkeys;

  /** Null where the app has none. */
  private final RecoveryCodes<T> recoveryCodes;

  private final Translating translating;
  private final Supplier<WorkflowSupport> workflows;
  private final SignInCodes codes;
  private final Clock clock;
  private final String issuer;
  final AccountFlows<T> accounts;
  private final Map<SignInForm, AtType<Values>> forms = new EnumMap<>(SignInForm.class);

  /** The forms with nothing but a button. They have the hidden field {@code confirmed}. */
  private static final List<SignInForm> BUTTONS =
      List.of(
          SignInForm.LINK_OPENED, SignInForm.SESSION_LIMIT, SignInForm.SEND_CODE, SignInForm.REMOVE_FACTOR,
          SignInForm.NEW_RECOVERY_CODES, SignInForm.FEW_RECOVERY_CODES);

  /** Up to so many recovery codes, the user is told that they are few. */
  private static final int FEW = 3;

  private final AtomicBoolean stepUpIgnored = new AtomicBoolean();

  /** What a form has: a type of its own, as the bundled forms have no classes. */
  record Values(Map<String, Object> map) {
    String text(String name) {
      return map.get(name) instanceof String text ? text : "";
    }

    boolean is(String name) {
      return Boolean.TRUE.equals(map.get(name));
    }
  }

  SignInFlows(
      AtSignIn<T> app,
      Users<T> users,
      Sessions sessions,
      SessionCookies cookies,
      AuthProperties set,
      Counters counters,
      Passkeys<T> passkeys,
      RecoveryCodes<T> recoveryCodes,
      Translating translating,
      Supplier<WorkflowSupport> workflows,
      String secret,
      String issuer) {
    this.app = app;
    this.users = users;
    this.sessions = sessions;
    this.cookies = cookies;
    this.set = set;
    this.counters = counters;
    this.passkeys = passkeys;
    this.recoveryCodes = recoveryCodes;
    this.translating = translating;
    this.workflows = workflows;
    this.clock = users.clock();
    this.codes = new SignInCodes(set.codes(), counters, clock, secret);
    this.issuer = issuer;
    this.accounts = new AccountFlows<>(this, app, users, set, counters, codes);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, String> messages() {
    try (InputStream in = SignInFlows.class.getResourceAsStream("messages.json")) {
      return (Map<String, String>) AtJson.parse(new String(in.readAllBytes(), StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  // ── The workflows ─────────────────────────────────────────────────────────

  void addTo(Workflows.Builder out) {
    app.forms()
        .forEach(
            (form, type) -> {
              AtType<?> own = AtType.of(type);
              if (own == null) {
                throw new IllegalArgumentException(type.getName() + " is no class generated from a model");
              }
              forms.put(form, type(own.node()));
            });
    if (forms.containsKey(SignInForm.SIGN_UP)) {
      forms.putIfAbsent(SignInForm.SIGN_UP_USERNAME, forms.get(SignInForm.SIGN_UP));
    }
    for (SignInForm form : SignInForm.values()) {
      forms.computeIfAbsent(form, one -> type(one.bundled()));
    }
    for (SignInForm form : BUTTONS) {
      if (!forms.get(form).node().type().propNames().contains("confirmed")) {
        throw new IllegalArgumentException(
            "The form for " + form + " does not say that the user has clicked: it has to extend the one it "
                + "replaces, which has the hidden field `confirmed`");
      }
    }
    out.flow(AtSignIn.LOGIN, login())
        .flow(AtSignIn.CHANGE_PASSWORD, changePassword())
        .flow(AtSignIn.FACTORS, changeFactors());
    step(out, "credentials", this::credentials);
    step(out, "begin", this::begin);
    step(out, "new-password", this::newPassword);
    step(out, "ask-email", step -> askAddress(step, EMAIL));
    step(out, "check-email", step -> checkAddress(step, EMAIL));
    step(out, "ask-phone", step -> askAddress(step, SMS));
    step(out, "check-phone", step -> checkAddress(step, SMS));
    step(out, "trusted", this::trusted);
    step(out, "choices", this::choices);
    step(out, "choose", this::choose);
    step(out, "send", this::send);
    step(out, "check", this::check);
    step(out, "check-app", this::checkApp);
    step(out, "check-passkey", this::checkPasskey);
    step(out, "check-recovery-code", this::checkRecoveryCode);
    step(out, "new-recovery-codes", this::newRecoveryCodes);
    step(out, "few-recovery-codes", this::fewRecoveryCodes);
    step(out, "step-up", this::stepUp);
    step(out, "only-factor", this::onlyFactor);
    step(out, "new-factor", this::newFactor);
    step(out, "new-factor-address", this::newFactorAddress);
    step(out, "new-factor-app", this::newFactorApp);
    step(out, "new-factor-send", this::newFactorSend);
    step(out, "new-factor-check", this::newFactorCheck);
    step(out, "new-passkey", this::newPasskey);
    step(out, "handle", this::handle);
    step(out, "end-sessions", this::endSessions);
    step(out, "trust", this::trust);
    step(out, "first-login", app::firstLogin);
    step(out, "terms", this::terms);
    step(out, "offer-passkey", this::offerPasskey);
    step(out, "save-consents", this::saveConsents);
    step(out, "session-limit", this::sessionLimit);
    step(out, "may-sign-in", this::maySignIn);
    step(out, "sign-in", this::signIn);
    accounts.addTo(out);
    step(out, "own", this::own);
    step(out, "change-password", this::passwordChange);
    step(out, "manage", this::manage);
    step(out, "confirm-send", this::confirmSend);
    step(out, "password-again", this::passwordAgain);
    step(out, "shown", this::shown);
    step(out, "menu", this::menu);
    step(out, "remove", this::remove);
    step(out, "managed", this::managed);
  }

  private static AtType<Values> type(AtNode form) {
    return new AtType<>(Values.class, form, SignInFlows::values);
  }

  @SuppressWarnings("unchecked")
  private static Values values(Object json) {
    return new Values((Map<String, Object>) json);
  }

  /** (the forms are told what is so when the workflow waits, and not when the step began) */
  void step(Workflows.Builder out, String name, StepHandler<SignInState> handler) {
    out.step(
        name(name),
        SignInState.class,
        step -> {
          SignInState state = step.context();
          if (state.own) {
            Session session = session();
            if (!session.userId().equals(state.userId)) {
              throw sessionNeeded();
            }
          }
          Pause pause;
          try {
            pause = handler.run(step);
          } catch (Pause thrown) {
            pause = thrown;
          } catch (UserException e) {
            // (someone has removed the user meanwhile)
            throw e.type() == UserException.Type.NOT_FOUND ? signInAgain() : e.answer();
          }
          if (pause != null) {
            tell(state);
            if (state.expiresBy != 0) {
              step.endsBy(Instant.ofEpochMilli(state.expiresBy));
            }
          }
          return pause;
        });
  }

  private static String name(String step) {
    return "auth/" + step;
  }

  /** The names of steps are among those of the app: ours are under {@code auth/}. */
  static final class Steps {
    private final Flow<SignInState> flow;

    Steps(Flow<SignInState> flow) {
      this.flow = flow;
    }

    Steps step(String name) {
      flow.step(name(name));
      return this;
    }

    Steps step(String name, Predicate<SignInState> when) {
      flow.step(name(name), when);
      return this;
    }

    Steps when(
        Predicate<SignInState> when, Consumer<Steps> steps) {
      flow.when(when, inner -> steps.accept(new Steps(inner)));
      return this;
    }

    Steps loop(
        Predicate<SignInState> when, Consumer<Steps> steps) {
      flow.loop(when, ROUNDS, inner -> steps.accept(new Steps(inner)));
      return this;
    }

    Steps endIf(Predicate<SignInState> when) {
      flow.breakIf(when);
      return this;
    }
  }

  private static Flow<SignInState> login() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new Steps(out)
        .step("credentials", state -> state.userId == null)
        .when(
            state -> state.linkUser != null && state.userId == null,
            link -> link.step("link").step("link-sent").step("link-opened").step("link-login"))
        .endIf(state -> state.userId == null)
        .step("begin")
        // (who has a second factor shows it before they choose a password or give an address)
        .when(state -> state.hadFactor, SignInFlows::secondFactor)
        .step("new-password", state -> state.newPassword)
        .step("end-sessions", state -> state.passwordChanged)
        .step("ask-email", state -> state.emailDue() && state.email == null)
        .step("check-email", SignInState::emailDue)
        .step("ask-phone", state -> state.phoneDue() && state.phone == null)
        .step("check-phone", SignInState::phoneDue)
        .step("only-factor")
        .when(state -> true, SignInFlows::secondFactor)
        .step(
            "trust",
            state ->
                state.verified
                    && state.newDevice
                    && (state.trust == TrustDevices.ALWAYS
                        || state.trust == TrustDevices.ASK && state.remember))
        .step("first-login", state -> state.firstLogin)
        .step("terms", SignInState::asksConsents)
        // (after a password, or a link)
        .step("offer-passkey", state -> state.passwordStamp != null && state.passkeyOffer == null)
        .step("new-recovery-codes", state -> "added".equals(state.passkeyOffer) && !state.codesDone)
        .step("few-recovery-codes", state -> state.recoveryCodesLeft != null && !state.fewCodesTold)
        .step("save-consents", state -> state.decidedAt != 0)
        .step("session-limit")
        .step("may-sign-in")
        .endIf(state -> state.aborted)
        .step("sign-in");
    return out;
  }

  /** Shows a second factor, or sets one up. */
  static void secondFactor(Steps steps) {
    steps.loop(
        state ->
            state.factors.need() != Factors.Need.NONE && (!state.verified || state.factorOwed()),
        round ->
            round
                .step(
                    "trusted",
                    state ->
                        !state.verified
                            && state.trust != TrustDevices.NO
                            // (a passkey needs no trusted browser, and does not make this one so)
                            && state.passkeySignIn == null
                            // (someone who is to show a factor again does so)
                            && state.stepUpReason == null)
                .step("choices", state -> !state.verified)
                .step(
                    "choose",
                    state ->
                        !state.verified
                            && state.method == null
                            && !state.byRecoveryCode
                            && state.choices().size() > 1)
                .when(state -> !state.verified && state.byMessage(), SignInFlows::code)
                .step("check-app", state -> !state.verified && TOTP.equals(state.method))
                .step("check-passkey", state -> !state.verified && PASSKEY.equals(state.method))
                .step("check-recovery-code", state -> !state.verified && state.byRecoveryCode)
                .when(
                    state -> !state.verified && state.choices().isEmpty(), SignInFlows::enrollment)
                .step("step-up", state -> state.verified && !state.stepUpAsked)
                .when(SignInState::factorOwed, SignInFlows::enrollment));
  }

  private static void code(Steps steps) {
    steps.step("send", state -> !state.codeSent()).step("check", state -> !state.aborted);
  }

  private static void enrollment(Steps steps) {
    steps
        .step("new-factor", state -> state.newMethod == null)
        .step("new-factor-address", state -> state.newByMessage() && state.newAddress == null)
        .step("new-factor-app", state -> TOTP.equals(state.newMethod) && !state.appShown)
        .step(
            "new-factor-send",
            state ->
                state.newByMessage()
                    && state.newAddress != null
                    && !state.enrolled
                    && !state.addressKnown
                    && !state.codeSent())
        .step(
            "new-factor-check",
            state ->
                !state.enrolled
                    && (TOTP.equals(state.newMethod)
                        ? state.appShown
                        : state.newMethod != null && state.newAddress != null))
        .step("handle", state -> state.enrolled && !state.handleDone && !state.invited)
        .step("new-passkey", state -> !state.enrolled && PASSKEY.equals(state.newMethod))
        // (for the day when it is lost)
        .step(
            "new-recovery-codes",
            state -> state.enrolled && state.setUp && !state.codesDone);
  }

  private static Flow<SignInState> changePassword() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new Steps(out).step("own").step("change-password");
    return out;
  }

  private static Flow<SignInState> changeFactors() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new Steps(out)
        .step("own")
        .step("manage")
        .when(
            state -> state.stepUp && !state.byPassword,
            all ->
                all.loop(
                    state -> !state.verified && !state.aborted,
                    round ->
                        round
                            .step("choices")
                            .step(
                                "choose",
                                state ->
                                    state.method == null
                                        && !state.byRecoveryCode
                                        && state.choices().size() > 1)
                            .step(
                                "confirm-send",
                                state -> state.byMessage() && !state.sendConfirmed && !state.codeSent())
                            .endIf(state -> state.aborted)
                            .when(SignInState::byMessage, SignInFlows::code)
                            .step("check-app", state -> !state.verified && TOTP.equals(state.method))
                            .step(
                                "check-passkey",
                                state -> !state.verified && PASSKEY.equals(state.method))
                            .step(
                                "check-recovery-code", state -> !state.verified && state.byRecoveryCode)))
        .step("password-again", state -> state.byPassword && !state.verified)
        .step("shown", state -> !state.aborted && state.stepUp && !state.stepUpDone)
        .step(
            "menu",
            state ->
                !state.aborted && state.stepUp && !state.firstFactor && state.action == null)
        .step("remove", state -> !state.aborted && "remove".equals(state.action))
        .step("new-recovery-codes", state -> !state.aborted && NEW_CODES.equals(state.action))
        .when(
            state ->
                !state.aborted
                    && !"remove".equals(state.action)
                    && !NEW_CODES.equals(state.action)
                    && ("replace".equals(state.action) || !state.candidates.isEmpty()),
            SignInFlows::enrollment)
        .step("managed");
    return out;
  }

  // ── What steps need ───────────────────────────────────────────────────────

  static HttpServletRequest request() {
    return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
  }

  static String ip() {
    String out = request().getRemoteAddr();
    return out == null ? "" : out;
  }

  static String cookie(String name) {
    Cookie out = WebUtils.getCookie(request(), name);
    return out == null || out.getValue().isEmpty() ? null : out.getValue();
  }

  /** Gives the browser a cookie with an answer that is not the last one. */
  void give(String name, String value, Duration kept) {
    HttpServletResponse response =
        ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getResponse();
    SessionCookies.add(response, cookies.of(name, value, "/", kept));
  }

  static RequestException sessionNeeded() {
    return RequestException.forbidden("Sign in to do this", "AOOTH_SESSION_REQUIRED", null);
  }

  /** The session of the user; not a token they have made for a program. */
  static Session session() {
    Session out = AtAuthController.current();
    if (out == null || !out.kind().equals(Sessions.SESSION)) {
      throw sessionNeeded();
    }
    return out;
  }

  /** A message in the language of the request. */
  String text(String code, Object... params) {
    Map<String, Object> values = new LinkedHashMap<>();
    for (int i = 0; i < params.length; i += 2) {
      values.put((String) params[i], params[i + 1]);
    }
    return translated(code, MESSAGES.get(code), values);
  }

  private String translated(String code, String template, Map<String, Object> params) {
    Translation now = translating.current();
    return now == null ? Messages.format(template, params) : now.message(code, template, params);
  }

  static RequestException refused(int status, String reason, String code) {
    return RequestException.refused(status, reason, MESSAGES.get(code), code, Map.of());
  }

  private static RequestException signInAgain() {
    return refused(410, "Gone", "SIGN_IN_AGAIN");
  }

  /**
   * Reads a form that has nothing but a button. What was sent for another form is no click on it: the user
   * is shown the form.
   */
  FormInput<Values> click(StepRun<SignInState> step, SignInForm form) {
    if (step.input() instanceof Map<?, ?> input
        && !input.containsKey("action")
        && input.get("formData") != null
        && !(input.get("formData") instanceof Map<?, ?> sent && "yes".equals(sent.get("confirmed")))) {
      throw ask(step, form);
    }
    return read(step, form);
  }

  /** (a client may leave out what its form does not show; no answer to what it does show is not a "no") */
  @SuppressWarnings("unchecked")
  private void fillHidden(StepRun<SignInState> step, SignInForm form) {
    if (!(step.input() instanceof Map<?, ?> input && input.get("formData") instanceof Map<?, ?> sent)) {
      return;
    }
    SignInState state = step.context();
    AtDef type = forms.get(form).node().type();
    if (!state.asksConsents() && needs(type, "consents") && !sent.containsKey("consents")) {
      ((Map<String, Object>) sent).put("consents", List.of());
    }
    boolean asksTrust =
        !state.verified
            && Boolean.TRUE.equals(state.asksTrust)
            && !Boolean.TRUE.equals(state.newPassword);
    if (!asksTrust && needs(type, "rememberDevice") && !sent.containsKey("rememberDevice")) {
      ((Map<String, Object>) sent).put("rememberDevice", false);
    }
  }

  private static boolean needs(AtDef type, String field) {
    return type.propNames().contains(field) && !type.prop(field).optional();
  }

  FormInput<Values> read(StepRun<SignInState> step, SignInForm form) {
    fillHidden(step, form);
    FormInput<Values> out = step.read(forms.get(form));
    if (out.action() == null) {
      app.received(step.context(), form, out.values());
    }
    return out;
  }

  Pause ask(StepRun<SignInState> step, SignInForm form) {
    return step.ask(forms.get(form));
  }

  Pause wrong(StepRun<SignInState> step, SignInForm form, String field, String message) {
    return ask(step, form).error(field, message);
  }

  /** @return whether it was sent */
  boolean send(SignInMessage.Kind kind, String method, String to, String code) {
    return send(kind, method, to, code, kind == SignInMessage.Kind.NEW_DEVICE ? browser() : null, null);
  }

  private boolean send(
      SignInMessage.Kind kind, String method, String to, String code, String device, Integer left) {
    try {
      app.deliver(
          message(kind, method, to, code, null, code == null ? null : set.codes().time(), device, left));
      return true;
    } catch (RuntimeException e) {
      LOG.error("A message of kind {} was not sent", kind, e);
      return false;
    }
  }

  SignInMessage message(
      SignInMessage.Kind kind, String method, String to, String code, String link, Duration time) {
    return message(kind, method, to, code, link, time, null, null);
  }

  private SignInMessage message(
      SignInMessage.Kind kind,
      String method,
      String to,
      String code,
      String link,
      Duration time,
      String device,
      Integer left) {
    Translation now = translating.current();
    return new SignInMessage(
        kind, method, to, code, link, time, now == null ? null : now.language(), device, left);
  }

  static String masked(String method, String address) {
    return new SecondFactor(method, true, address).masked();
  }

  // ── What forms are told ───────────────────────────────────────────────────

  private void tell(SignInState state) {
    Map<String, Object> password = new LinkedHashMap<>();
    Map<String, Object> messages = null;
    if (state.newPassword != null || state.passwordReason != null || state.tellsRules) {
      if (state.passwordTexts != null) {
        password.put("heading", text(state.passwordTexts + "_HEADING"));
        password.put("intro", text(state.passwordTexts + "_INTRO"));
      }
      if (state.tellsRules) {
        password.put("policies", users.sentRules().stream().map(this::translated).toList());
      }
      String differ = text("PASSWORDS_DO_NOT_MATCH");
      if (!differ.equals(MESSAGES.get("PASSWORDS_DO_NOT_MATCH"))) {
        messages = Map.of("PASSWORDS_DO_NOT_MATCH", differ);
      }
    }
    state.told = state.told(password, messages);
  }

  private Map<String, Object> translated(Map<String, Object> rule) {
    Map<String, Object> out = new LinkedHashMap<>(rule);
    out.computeIfPresent(
        "description",
        (name, text) -> translated(rule, rule.get("code") == null ? null : "_DESCRIPTION", (String) text));
    out.computeIfPresent("errorMessage", (name, text) -> translated(rule, "", (String) text));
    return out;
  }

  /** (texts of rules have their values in them already, for who has no translation) */
  private String translated(Map<String, Object> rule, String suffix, String text) {
    if (text.isEmpty()) {
      return text;
    }
    String code = rule.get("code") instanceof String known && suffix != null ? known + suffix : text;
    Translation now = translating.current();
    return now == null ? text : now.message(code, text, params(rule));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> params(Map<String, Object> rule) {
    return rule.get("params") instanceof Map<?, ?> params ? (Map<String, Object>) params : Map.of();
  }

  /** Why a password was refused. */
  String text(UserException e) {
    Translation now = translating.current();
    return now == null ? e.getMessage() : e.text(now);
  }

  // ── The password ──────────────────────────────────────────────────────────

  private Pause credentials(StepRun<SignInState> step) {
    SignInState state = step.context();
    Alternatives offered = app.alternatives(state);
    state.alternatives = new LinkedHashMap<>();
    state.alternatives.put("forgotPassword", offered.recoveryUrl() != null);
    state.alternatives.put("signup", offered.signupUrl() != null);
    state.alternatives.put("magicLink", offered.link());
    boolean byPasskey = offered.passkey() && passkeys != null;
    PasskeyChallenge asked = byPasskey ? askPasskey(state, PasskeyChallenge.Purpose.LOGIN, null) : null;
    // (the password is still empty with most of them)
    String action = step.action(forms.get(SignInForm.LOGIN));
    if (action != null) {
      if (action.equals("forgotPassword") && offered.recoveryUrl() != null) {
        String typed = typed(step.input(), "username");
        step.finish(
            Finish.done().go(Go.to(with(offered.recoveryUrl(), "username", typed), "forgot-password")));
        return null;
      }
      if (action.equals("signup") && offered.signupUrl() != null) {
        step.finish(Finish.done().go(Go.to(offered.signupUrl(), "signup")));
        return null;
      }
      if (action.equals("magicLink") && offered.link()) {
        state.linkUser = "";
        state.passkey = null;
        return null;
      }
      if (action.equals(PASSKEY) && byPasskey) {
        return passkeySignIn(step, asked);
      }
      // (one that is not offered: what came with it is read as the form)
      if (step.input() instanceof Map<?, ?> sent && sent.get("formData") != null) {
        sent.remove("action");
      } else {
        return ask(step, SignInForm.LOGIN);
      }
    }
    Values sent = read(step, SignInForm.LOGIN).value();
    SignIn<T> found;
    try {
      found = users.check(sent.text("username"), sent.text("password"), users.lockout());
    } catch (UserException e) {
      return ask(step, SignInForm.LOGIN)
          .error(
              text(
                  readsLocked(e, sent.text("username"))
                      ? "AOOTH_ACCOUNT_LOCKED"
                      : "INVALID_CREDENTIALS"));
    }
    forgetTries(sent.text("username"));
    state.passkey = null;
    found(step, found.user());
    return null;
  }

  /**
   * A passkey stands for both factors, and what is with the password plays no part. Whatever is wrong with it
   * reads the same; the log has the reason.
   */
  private Pause passkeySignIn(StepRun<SignInState> step, PasskeyChallenge asked) {
    SignInState state = step.context();
    PasskeySignIn<T> found;
    try {
      found = passkeys.check(typed(step.input(), PASSKEY), asked);
    } catch (UserException e) {
      passkeyRefused(state, e, PasskeyChallenge.Purpose.LOGIN, null);
      return ask(step, SignInForm.LOGIN).error(text("PASSKEY_INVALID"));
    }
    state.passkey = null;
    state.passkeySignIn = mark(PASSKEY, found.passkey().id());
    known(step, found.user());
    return null;
  }

  /** What is in a field, whatever the others have. */
  private static String typed(Object input, String field) {
    return input instanceof Map<?, ?> sent
            && sent.get("formData") instanceof Map<?, ?> form
            && form.get(field) instanceof String text
        ? text
        : "";
  }

  /** The address of a page with one more parameter. */
  static String with(String page, String name, String value) {
    int at = page.indexOf('#');
    String before = at < 0 ? page : page.substring(0, at);
    return before
        + (before.contains("?") ? "&" : "?")
        + name
        + "="
        + URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
        + (at < 0 ? "" : page.substring(at));
  }

  /** Who signs in is known. */
  void found(StepRun<SignInState> step, User<T> user) {
    known(step, user);
    SignInState state = step.context();
    state.passwordStamp = user.passwordChanged();
    if (app.mustChangePassword(state, user)) {
      state.passwordReason = user.initialPassword() ? "INITIAL" : "EXPIRED";
    }
  }

  private void known(StepRun<SignInState> step, User<T> user) {
    SignInState state = step.context();
    once(step);
    ends(state);
    state.userId = user.id();
    state.firstLogin = user.lastLogin() == 0;
    state.notices = users.emailOf(user);
    for (SecondFactor factor : user.factors()) {
      if (factor.confirmed() && factor.name().equals(EMAIL)) {
        state.notices = factor.value();
        state.emailConfirmed = true;
      } else if (factor.confirmed() && factor.name().equals(SMS)) {
        state.phone = factor.value();
        state.phoneConfirmed = true;
      }
    }
  }

  /**
   * Whoever sends this has shown something: another one, who has started this and has its token, does not go
   * on with it. And it is not left open for ever.
   */
  static void proven(StepRun<SignInState> step) {
    step.renewToken();
    ends(step.context());
  }

  private static void ends(SignInState state) {
    if (state.expiresBy == 0) {
      state.expiresBy = System.currentTimeMillis() + OPEN.toMillis();
    }
  }

  /** From here on a token is good once. */
  void once(StepRun<SignInState> step) {
    step.keepIn(workflows.get().once());
  }

  /**
   * Whether someone who could not sign in is told that the account is locked. Every name is counted for
   * this, whether there is an account or not: or the message would say which have one.
   */
  private boolean readsLocked(UserException e, String name) {
    boolean locked = e.type() == UserException.Type.LOCKED;
    if (set.lockouts() == AuthProperties.Lockouts.HIDDEN) {
      return false;
    }
    if (set.lockouts() == AuthProperties.Lockouts.TOLD) {
      return locked;
    }
    Lockout lockout = users.lockout();
    if (lockout.attempts() == 0) {
      return locked;
    }
    String lock = "locked:" + tries(name);
    String tried = MemoryCounters.CHEAP + tries(name);
    if (counters.count(lock) > 0) {
      if (lockout.time().isZero()) {
        counters.keep(lock, TRIED);
      }
      return true;
    }
    if (locked) {
      // (by the app, or by tries under another name)
      countTry(lock, tried, lockout);
      return true;
    }
    countTry(lock, tried, lockout);
    return false;
  }

  private void countTry(String lock, String tried, Lockout lockout) {
    long tries = counters.hit(tried, TRIED);
    if (tries > 1) {
      counters.keep(tried, TRIED);
    }
    if (tries >= lockout.attempts()) {
      counters.hit(lock, lockout.time().isZero() ? TRIED : lockout.time());
      counters.reset(tried);
    }
  }

  private static String tries(String name) {
    return SignInCodes.sha256(name.strip().toLowerCase(Locale.ROOT));
  }

  /** (with the right password a name is no longer locked) */
  void forgetTries(String name) {
    counters.reset("locked:" + tries(name));
    counters.reset(MemoryCounters.CHEAP + tries(name));
  }

  /** What the app wants of this user. */
  private Pause begin(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.newPassword = state.passwordReason != null;
    state.consents = List.copyOf(app.consents(state));
    state.trust = app.trust(state);
    if (state.trust != TrustDevices.NO && !users.knowsDevices()) {
      LOG.error(
          "Browsers are to be trusted, but there is no secret for their cookies, so none is: call "
              + "deviceSecret(...) where the Users are built");
      state.trust = TrustDevices.NO;
    }
    state.needsEmail = app.needsEmail(state);
    state.needsPhone = app.needsPhone(state);
    User<T> user = users.get(state.userId);
    state.hadFactor = !factors(user, null).isEmpty();
    state.factors = wanted(state);
    if (state.factors.need() == Factors.Need.NONE && !stepUpIgnored.get() && asksInVain(state)) {
      tellIgnored();
    }
    return null;
  }

  private Factors wanted(SignInState state) {
    Factors out = app.factors(state);
    if (passkeys == null && out.methods().contains(PASSKEY)) {
      throw new IllegalStateException("factors() offers passkeys: they need atscript.auth.passkeys.rp-id");
    }
    return out;
  }

  boolean hasPasskeys() {
    return passkeys != null;
  }

  /** (asked for the log only: the sign-in does not depend on it) */
  private boolean asksInVain(SignInState state) {
    try {
      return app.stepUp(state) != null;
    } catch (RuntimeException e) {
      return false;
    }
  }

  private void tellIgnored() {
    if (!stepUpIgnored.getAndSet(true)) {
      LOG.warn(
          "stepUp() asks for a second factor, but factors() offers none: the user signs in without one. "
              + "Offer at least one, or keep the user out in afterLogin()");
    }
  }

  /** (where there is one second factor to set up, nobody is asked which) */
  private Pause onlyFactor(StepRun<SignInState> step) {
    SignInState state = step.context();
    List<String> methods = state.factors.methods();
    if (state.newMethod == null
        && methods.size() == 1
        && factors(users.get(state.userId), null).isEmpty()) {
      state.newMethod = methods.get(0);
    }
    return null;
  }

  private void agree(StepRun<SignInState> step, SignInForm form, Values in) {
    SignInState state = step.context();
    if (!state.asksConsents()) {
      return;
    }
    Set<String> agreed = new LinkedHashSet<>();
    if (in.map().get("consents") instanceof List<?> ids) {
      state.consents.stream().map(Consent::id).filter(ids::contains).forEach(agreed::add);
    }
    for (Consent one : state.consents) {
      if (one.required() != null && !one.required().isEmpty() && !agreed.contains(one.id())) {
        throw wrong(step, form, "consents", one.required());
      }
    }
    state.accepted = List.copyOf(agreed);
    state.decidedAt = clock.millis();
  }

  private Pause newPassword(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.tellsRules = true;
    factorFirst(state);
    state.passwordTexts = "SET_PASSWORD_" + state.passwordReason;
    sameForm(state, state.invited ? accounts.invited(state) : users.get(state.userId));
    Values in = read(step, SignInForm.NEW_PASSWORD).value();
    String next = password(step, SignInForm.NEW_PASSWORD, in);
    agree(step, SignInForm.NEW_PASSWORD, in);
    try {
      if (state.invited) {
        accounts.claim(step, next);
      } else {
        state.passwordStamp =
            users
                .setPassword(state.userId, next, state.passwordFormStamp)
                .orElseThrow(() -> refused(410, "Gone", "PASSWORD_CHANGED_SIGN_IN_AGAIN"));
        proven(step);
      }
    } catch (UserException e) {
      return wrong(step, SignInForm.NEW_PASSWORD, "newPassword", text(e));
    }
    state.passwordFormStamp = null;
    state.passwordReason = null;
    state.passwordTexts = null;
    state.passwordChanged = true;
    state.newPassword = false;
    return null;
  }

  /** (a form for a password that was changed in the meantime is not for the one there is now) */
  private void sameForm(SignInState state, User<T> user) {
    if (state.passwordFormStamp == null) {
      state.passwordFormStamp = user.passwordChanged();
    } else if (state.passwordFormStamp != user.passwordChanged()) {
      throw refused(410, "Gone", "PASSWORD_CHANGED_SIGN_IN_AGAIN");
    }
  }

  /** The new password of a form that has it twice. */
  private String password(StepRun<SignInState> step, SignInForm form, Values in) {
    String next = in.text("newPassword");
    if (!next.equals(in.text("confirmPassword"))) {
      throw wrong(step, form, "confirmPassword", text("PASSWORDS_DO_NOT_MATCH"));
    }
    if (next.length() < MIN_LENGTH
        && users.sentRules().stream().noneMatch(rule -> "PP_MIN_LENGTH".equals(rule.get("code")))) {
      throw wrong(
          step,
          form,
          "newPassword",
          translated(
              "PP_MIN_LENGTH",
              "Password must be at least {min} characters long",
              Map.of("min", MIN_LENGTH)));
    }
    return next;
  }

  // ── Second factors ────────────────────────────────────────────────────────

  private static boolean known(String method) {
    return EMAIL.equals(method) || SMS.equals(method) || TOTP.equals(method);
  }

  /**
   * The factors of a user that can be asked for, with one for all passkeys: also where the app has none, as
   * whoever has only these does have a second factor.
   *
   * @param own leaves out the addresses that were confirmed in the same sign-in: they show nothing new. Or
   *     null
   */
  private static List<SecondFactor> factors(User<?> user, SignInState own) {
    Stream<SecondFactor> passkeys =
        user.hasPasskey() ? Stream.of(new SecondFactor(PASSKEY, true, "")) : Stream.empty();
    return Stream.concat(
            user.factors().stream().filter(one -> one.confirmed() && known(one.name())), passkeys)
        .filter(
            one ->
                own == null
                    || !(one.name().equals(EMAIL) && own.emailConfirmed && one.value().equals(own.email)
                        || one.name().equals(SMS) && own.phoneConfirmed && one.value().equals(own.phone)))
        .toList();
  }

  /** Whether there is a second factor that can be asked for. */
  static boolean hasFactor(User<?> user) {
    return !factors(user, null).isEmpty();
  }

  /** Those the app offers, with the address it wants. */
  private List<SecondFactor> offered(SignInState state, User<?> user, SignInState own) {
    return factors(user, own).stream()
        .filter(one -> state.factors.methods().contains(one.name()))
        .filter(
            one -> {
              String address =
                  one.name().equals(EMAIL) || one.name().equals(SMS) ? address(state, one.name()) : null;
              return address == null
                  || address.equalsIgnoreCase(plain(one.name(), one.value() == null ? "" : one.value()));
            })
        .toList();
  }

  /** The address the app has for a user, or null. */
  private String address(SignInState state, String method) {
    String out = app.addressOf(state, method);
    return out == null || out.isBlank() ? null : plain(method, out);
  }

  private static String plain(String method, String address) {
    return method.equals(SMS) ? address.strip().replaceAll("[\\s().-]", "") : address.strip();
  }

  /**
   * Before a user changes how they sign in: they have to be the one who knew the password, and to have shown
   * the second factor they have, even one that was set up a moment ago.
   */
  private void factorFirst(SignInState state) {
    if (state.proven) {
      return;
    }
    User<T> user = users.find(state.userId).orElseThrow(SignInFlows::signInAgain);
    stands(state, user);
    // (a token of before there was a factor does not add one more, or change it)
    if (state.firstFactor && hasFactor(user)) {
      throw signInAgain();
    }
    if (state.verified && !state.skipped) {
      if (state.onlyDropped && !state.enrolled && !offered(state, user, state).isEmpty()) {
        throw signInAgain();
      }
      return;
    }
    if (app.factors(state).need() != Factors.Need.NONE && owesFactor(state, user)) {
      throw signInAgain();
    }
  }

  /** Refuses to go on with a form that was left open: the account may have changed hands since. */
  private void stands(SignInState state, User<T> user) {
    if (state.passwordStamp != null && state.passwordStamp != user.passwordChanged()) {
      throw refused(410, "Gone", "PASSWORD_CHANGED_SIGN_IN_AGAIN");
    }
    if (!user.active() || users.isLocked(user) || takenBack(state, user)) {
      throw signInAgain();
    }
  }

  /** Whether the user has a factor other than an address that was confirmed here. */
  private static boolean owesFactor(SignInState state, User<?> user) {
    return !factors(user, state.hadFactor ? null : state).isEmpty();
  }

  /** A second factor as a text that changes with it; its value may be a secret. */
  private static String mark(String method, String value) {
    return SignInCodes.sha256(method + "\n" + (value == null ? "" : value));
  }

  private static void show(SignInState state, String factor) {
    if (factor != null) {
      state.shown = state.shown == null ? new ArrayList<>() : new ArrayList<>(state.shown);
      state.shown.add(factor);
    }
  }

  /**
   * Whether the second factor that was shown is none of the user's any more, or the browser that stood in for
   * it no longer trusted, or the passkey gone the user has signed in with.
   */
  private boolean takenBack(SignInState state, User<?> user) {
    List<String> there = marks(user);
    boolean gone =
        state.shown == null
            ? remembered(state) && !trusts(state, state.trustedToken)
            : state.shown.stream().noneMatch(there::contains);
    return gone || state.passkeySignIn != null && !there.contains(state.passkeySignIn);
  }

  private static List<String> marks(User<?> user) {
    return Stream.concat(
            user.factors().stream()
                .filter(SecondFactor::confirmed)
                .map(one -> mark(one.name(), one.value())),
            user.passkeys().stream().map(one -> mark(PASSKEY, one.id())))
        .toList();
  }

  /** Whether a trusted browser stands in for the second factor. */
  private static boolean remembered(SignInState state) {
    return state.trustedToken != null && !state.newDevice;
  }

  private boolean trusts(SignInState state, String token) {
    return users.isTrusted(state.userId, token, set.devices().sameAddress() ? ip() : null);
  }

  /** Whether the browser is one the user trusts. */
  private Pause trusted(StepRun<SignInState> step) {
    SignInState state = step.context();
    String token = cookie(set.devices().trustedName());
    state.newDevice = true;
    if (token == null
        || !users.knowsDevices()
        || state.changesCredentials()
        || state.factors.need() == Factors.Need.REQUIRED
            && offered(state, users.get(state.userId), null).isEmpty()) {
      return null;
    }
    if (trusts(state, token)) {
      // (it is the browser of whoever sends this, and the token may have come from someone else)
      proven(step);
      state.verified = true;
      state.trustedToken = token;
      state.newDevice = false;
    }
    return null;
  }

  /** What the user can choose from; with one, or one they like best, there is nothing to choose. */
  private Pause choices(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.passkeySignIn != null && state.stepUpReason == null) {
      state.verified = true;
      return null;
    }
    User<T> user = users.get(state.userId);
    List<SecondFactor> all = factors(user, null);
    List<SecondFactor> out =
        all.stream().filter(one -> state.factors.methods().contains(one.name())).toList();
    if (!state.manages) {
      List<SecondFactor> usable = out;
      out = offered(state, user, null);
      state.onlyDropped = out.isEmpty() && !all.isEmpty();
      if (state.onlyDropped) {
        out =
            (usable.isEmpty() ? all : usable)
                .stream().filter(one -> passkeys != null || known(one.name())).toList();
        if (out.isEmpty()) {
          LOG.warn(
              "User {} has only passkeys as second factors, and this app takes none: they cannot sign in. "
                  + "Set atscript.auth.passkeys.rp-id, to the domain these passkeys are for",
              state.userId);
          throw refused(403, "Forbidden", "AOOTH_ACCOUNT_CANNOT_SIGN_IN");
        }
      }
    } else if (state.byEmail && user.verifiedEmail() != null) {
      out = List.of(new SecondFactor(EMAIL, true, user.verifiedEmail()));
    } else if (out.isEmpty()) {
      throw signInAgain();
    }
    String first = state.byEmail ? EMAIL : user.defaultFactor();
    state.choices = choices(out, first);
    List<String> names = out.stream().map(SecondFactor::name).toList();
    if (!names.contains(state.method)) {
      state.method = null;
    }
    if (recoveryCodes != null) {
      state.recoveryCodes = user.recoveryCodes() > 0 && hasFactor(user);
    }
    state.asksTrust = state.trust == TrustDevices.ASK && state.passkeySignIn == null;
    if (state.byRecoveryCode) {
      return null;
    }
    if (!state.ignoreDefault && first != null && names.contains(first)) {
      state.method = first;
    } else if (names.size() == 1) {
      state.method = names.get(0);
    }
    return null;
  }

  private static List<SignInState.Choice> choices(List<SecondFactor> factors, String first) {
    return factors.stream()
        .map(
            one ->
                new SignInState.Choice(
                    one.name(), one.name(), one.masked(), one.name().equals(first)))
        .toList();
  }

  private Pause choose(StepRun<SignInState> step) {
    SignInState state = step.context();
    FormInput<Values> in = read(step, SignInForm.CHOOSE_FACTOR);
    if (usesCode(step, SignInForm.CHOOSE_FACTOR, in.action())) {
      return null;
    }
    if (in.action() != null) {
      return ask(step, SignInForm.CHOOSE_FACTOR);
    }
    String chosen = in.value().text("methodName");
    if (state.choices().stream().noneMatch(one -> one.methodName().equals(chosen))) {
      return wrong(step, SignInForm.CHOOSE_FACTOR, "methodName", text("UNKNOWN_MFA_METHOD"));
    }
    long until = state.resendBy.getOrDefault(chosen, 0L);
    if (until > clock.millis()) {
      return ask(step, SignInForm.CHOOSE_FACTOR)
          .error(
              text(
                  "AOOTH_RESEND_WAIT_CHANNEL",
                  "seconds", codes.seconds(until),
                  "channel", chosen.equals(SMS) ? "SMS" : "email"));
    }
    state.method = chosen;
    state.sendConfirmed = true;
    // (once it is shown: until then only the password was)
    state.wantsFirst = in.value().is("saveAsDefault") ? chosen : null;
    return null;
  }

  private void makeDefault(String userId, String method) {
    try {
      users.setDefaultFactor(userId, method);
    } catch (UserException e) {
      if (e.type() == UserException.Type.MFA_NOT_CONFIGURED) {
        throw signInAgain();
      }
      throw e.answer();
    }
  }

  // ── Codes ─────────────────────────────────────────────────────────────────

  private static String binding(SignInState state, String address) {
    return state.userId + "|" + address;
  }

  /** Sends a code to the second factor that was chosen. */
  private Pause send(StepRun<SignInState> step) {
    SignInState state = step.context();
    User<T> user = users.get(state.userId);
    String address =
        state.byEmail
            ? user.verifiedEmail()
            : user.factors().stream()
                .filter(one -> one.confirmed() && one.name().equals(state.method))
                .map(SecondFactor::value)
                .findFirst()
                .orElse(null);
    if (address == null) {
      throw signInAgain();
    }
    boolean may = codes.maySend(SignInCodes.target("factor", state.userId, address), state.userId, ip());
    String code = codes.make(state, binding(state, address), may);
    may = may && send(SignInMessage.Kind.CODE, state.method, address, code);
    state.codeAddress = address;
    state.codeMethod = state.method;
    state.codeFactor = state.byEmail ? null : mark(state.method, address);
    codes.sent(state, may, masked(state.method, address));
    state.resendBy.put(state.method, state.resendAt);
    return null;
  }

  private Pause check(StepRun<SignInState> step) {
    SignInState state = step.context();
    FormInput<Values> in = read(step, SignInForm.CODE);
    String target = SignInCodes.target("factor", state.userId, state.codeAddress);
    if (usesCode(step, SignInForm.CODE, in.action())) {
      return null;
    }
    if (in.action() != null) {
      switch (in.action()) {
        case "resend" -> {
          if (state.resendAt > clock.millis() || codes.mustWait(target, ip())) {
            return ask(step, SignInForm.CODE)
                .error(text("AOOTH_RESEND_WAIT", "seconds", codes.seconds(state.resendAt)));
          }
          // (the next round sends one)
          state.clearCode();
          return null;
        }
        case "useDifferentMethod" -> {
          state.ignoreDefault = true;
          state.method = null;
          state.clearCode();
          state.resendAt = 0;
          return null;
        }
        default -> {
          return ask(step, SignInForm.CODE);
        }
      }
    }
    SignInCodes.Wrong wrong =
        codes.check(
            state, in.value().text("code"), binding(state, state.codeAddress), target, ip());
    if (wrong != null) {
      return wrong(step, SignInForm.CODE, "code", text(wrong.message));
    }
    if (state.codeMethod.equals(EMAIL)) {
      users.setVerifiedEmail(state.userId, state.codeAddress);
    }
    state.notSent = false;
    show(state, state.codeFactor);
    verified(step, in.value());
    return null;
  }

  private void verified(StepRun<SignInState> step, Values in) {
    SignInState state = step.context();
    proven(step);
    if (state.method.equals(state.wantsFirst)) {
      makeDefault(state.userId, state.method);
    }
    state.wantsFirst = null;
    state.verified = true;
    if (state.stepUpReason == null) {
      state.stepUpAsked = false;
    }
    if (state.trust == TrustDevices.ASK) {
      state.remember = in.is("rememberDevice");
    }
  }

  private Pause checkApp(StepRun<SignInState> step) {
    SignInState state = step.context();
    FormInput<Values> in = read(step, SignInForm.APP_CODE);
    if (usesCode(step, SignInForm.APP_CODE, in.action())) {
      // (those there are now: an administrator may have removed one meanwhile)
      return choices(step);
    }
    if ("useDifferentMethod".equals(in.action())) {
      state.ignoreDefault = true;
      state.method = null;
      return null;
    }
    if (in.action() != null) {
      return ask(step, SignInForm.APP_CODE);
    }
    // (read before: one that is replaced meanwhile was not shown)
    String shown =
        users.get(state.userId).factors().stream()
            .filter(one -> one.confirmed() && one.name().equals(TOTP))
            .map(one -> mark(TOTP, one.value()))
            .findFirst()
            .orElse(null);
    try {
      users.verifyTotp(state.userId, in.value().text("code"));
    } catch (UserException e) {
      if (e.type() == UserException.Type.MFA_NOT_CONFIGURED) {
        throw refused(400, "Bad Request", "TOTP_NOT_CONFIGURED");
      }
      return codeRefused(step, SignInForm.APP_CODE, e);
    }
    show(state, shown);
    verified(step, in.value());
    return null;
  }

  // ── Passkeys ──────────────────────────────────────────────────────────────

  /**
   * Puts a request for a passkey on the form that is shown next: the one that is still open, or a new one.
   *
   * @param userId whose passkey. All steps but the form to sign in have it: without, any passkey is right
   * @return the challenge that was open, which the answer in this request belongs to; or null
   */
  private PasskeyChallenge askPasskey(SignInState state, PasskeyChallenge.Purpose purpose, String userId) {
    PasskeyChallenge open = state.passkey == null ? null : state.passkey.challenge();
    if (open != null
        && open.purpose() == purpose
        && Objects.equals(open.userId(), userId)
        && clock.millis() < open.expiresAt()) {
      return open;
    }
    newRequest(state, purpose, userId);
    return null;
  }

  private void newRequest(SignInState state, PasskeyChallenge.Purpose purpose, String userId) {
    if (purpose == PasskeyChallenge.Purpose.LOGIN) {
      try {
        state.passkey = userId == null ? passkeys.signInOptions() : passkeys.proofOptions(userId);
      } catch (UserException e) {
        // (the last one was removed elsewhere)
        throw e.type() == UserException.Type.PASSKEY_NOT_FOUND ? signInAgain() : e;
      }
      return;
    }
    if (state.invited) {
      accounts.invited(state);
    }
    PasskeyRequest request = passkeys.addOptions(userId);
    String link = request.challenge().inviteNonce();
    if (state.invited && link != null && !link.isEmpty() && !link.equals(state.inviteNonce)) {
      // (sent again since the check before)
      throw refused(410, "Gone", "INVITE_REPLACED");
    }
    state.passkey = request;
  }

  /** The form is shown again, with a new request. */
  private void passkeyRefused(
      SignInState state, UserException e, PasskeyChallenge.Purpose purpose, String userId) {
    if (e.type() == UserException.Type.BUSY) {
      throw e;
    }
    LOG.warn("A passkey was refused: {} {}", e.type(), e.details());
    newRequest(state, purpose, userId);
  }

  private Pause checkPasskey(StepRun<SignInState> step) {
    SignInState state = step.context();
    PasskeyChallenge asked = askPasskey(state, PasskeyChallenge.Purpose.LOGIN, state.userId);
    FormInput<Values> in = readPasskey(step, SignInForm.PASSKEY);
    if (usesCode(step, SignInForm.PASSKEY, in.action())) {
      return null;
    }
    if ("useDifferentMethod".equals(in.action())) {
      state.ignoreDefault = true;
      state.method = null;
      state.passkey = null;
      return null;
    }
    if (in.action() != null) {
      return ask(step, SignInForm.PASSKEY);
    }
    try {
      show(state, mark(PASSKEY, passkeys.check(in.value().text(PASSKEY), asked).passkey().id()));
    } catch (UserException e) {
      passkeyRefused(state, e, PasskeyChallenge.Purpose.LOGIN, state.userId);
      return ask(step, SignInForm.PASSKEY)
          .error(text(e.type() == UserException.Type.LOCKED ? "AOOTH_ACCOUNT_LOCKED" : "PASSKEY_INVALID"));
    }
    state.passkey = null;
    verified(step, in.value());
    return null;
  }

  /** (the button that has the passkey sends the whole form) */
  private FormInput<Values> readPasskey(StepRun<SignInState> step, SignInForm form) {
    if (step.input() instanceof Map<?, ?> sent && PASSKEY.equals(sent.get("action"))) {
      sent.remove("action");
    }
    return read(step, form);
  }

  /** A passkey is made and shown to work in one step. The others of the user stay. */
  private Pause newPasskey(StepRun<SignInState> step) {
    SignInState state = step.context();
    factorFirst(state);
    mode(state);
    PasskeyChallenge asked = askPasskey(state, PasskeyChallenge.Purpose.ADD, state.userId);
    FormInput<Values> in = readPasskey(step, SignInForm.NEW_PASSKEY);
    if (leaves(state, in.action()) || goesBack(state, in.action())) {
      return null;
    }
    Pause wrong = addPasskey(step, SignInForm.NEW_PASSKEY, in, asked);
    if (wrong != null) {
      return wrong;
    }
    state.enrolled = true;
    state.setUp = true;
    state.verified = true;
    return null;
  }

  /** @return null when it was added */
  private Pause addPasskey(
      StepRun<SignInState> step, SignInForm form, FormInput<Values> in, PasskeyChallenge asked) {
    SignInState state = step.context();
    if (in.action() != null) {
      return ask(step, form);
    }
    String name = in.value().text("name").strip();
    Passkey added;
    try {
      added = passkeys.add(state.userId, in.value().text(PASSKEY), asked, name.isEmpty() ? browser() : name);
    } catch (UserException e) {
      passkeyRefused(state, e, PasskeyChallenge.Purpose.ADD, state.userId);
      return ask(step, form).error(text(e));
    }
    proven(step);
    show(state, mark(PASSKEY, added.id()));
    state.passkey = null;
    tellOwner(state, SignInMessage.Kind.PASSKEY_ADDED, added.name(), null);
    return null;
  }

  /** (someone else may have done it) */
  private void tellOwner(SignInState state, SignInMessage.Kind kind, String device, Integer left) {
    String to = state.notices == null ? users.emailOf(users.get(state.userId)) : state.notices;
    if (to != null) {
      send(kind, EMAIL, to, null, device, left);
    }
  }

  // ── Recovery codes ────────────────────────────────────────────────────────

  /** Whether the user has chosen, on a form that asks for a second factor, to show a recovery code. */
  private boolean usesCode(StepRun<SignInState> step, SignInForm form, String action) {
    if (!"useRecoveryCode".equals(action)) {
      return false;
    }
    SignInState state = step.context();
    if (!Boolean.TRUE.equals(state.recoveryCodes)) {
      throw ask(step, form);
    }
    state.byRecoveryCode = true;
    state.method = null;
    state.passkey = null;
    state.clearCode();
    state.resendAt = 0;
    return true;
  }

  /** It counts as the second factor, but does not make the browser a trusted one. */
  private Pause checkRecoveryCode(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.RECOVERY_CODE;
    FormInput<Values> in = read(step, form);
    if ("useDifferentMethod".equals(in.action())) {
      state.byRecoveryCode = false;
      state.ignoreDefault = true;
      return null;
    }
    if (in.action() != null) {
      return ask(step, form);
    }
    // (read before: a factor that is added meanwhile is none it stands in for)
    List<String> factors = marks(users.get(state.userId));
    try {
      state.recoveryCodesLeft = recoveryCodes.check(state.userId, in.value().text("code"));
    } catch (UserException e) {
      return codeRefused(step, form, e);
    }
    state.byRecoveryCode = false;
    proven(step);
    factors.forEach(one -> show(state, one));
    state.verified = true;
    state.newDevice = false;
    if (state.stepUpReason == null) {
      state.stepUpAsked = false;
    }
    tellOwner(state, SignInMessage.Kind.RECOVERY_CODE_USED, null, state.recoveryCodesLeft);
    return null;
  }

  private Pause codeRefused(StepRun<SignInState> step, SignInForm form, UserException e) {
    if (e.type() == UserException.Type.LOCKED || e.details().get("lockEnds") != null) {
      return ask(step, form).error(text("AOOTH_ACCOUNT_LOCKED"));
    }
    return switch (e.type()) {
      case INACTIVE, MFA_INVALID, MFA_NOT_CONFIGURED ->
          wrong(step, form, "code", text("AOOTH_INVALID_CODE"));
      default -> throw e;
    };
  }

  /**
   * Shows a new list: after a second factor was set up, if the user has no codes, and when they ask for one.
   * It takes the place of the old one once the user has saved it: a page that was closed changes nothing.
   */
  private Pause newRecoveryCodes(StepRun<SignInState> step) {
    SignInState state = step.context();
    boolean again = NEW_CODES.equals(state.action);
    User<T> user = users.get(state.userId);
    if (recoveryCodes == null || !again && user.recoveryCodes() > 0) {
      state.newCodes = null;
      state.codesDone = true;
      return null;
    }
    if (!state.invited) {
      stands(state, user);
    }
    if (state.newCodes == null) {
      state.newCodes = RecoveryCodes.generate();
      state.codesFor = RecoveryCodes.state(user);
    }
    FormInput<Values> in = click(step, SignInForm.NEW_RECOVERY_CODES);
    boolean cancelled = "cancel".equals(in.action());
    if (in.action() != null && !cancelled) {
      return ask(step, SignInForm.NEW_RECOVERY_CODES);
    }
    if (!cancelled) {
      String made = state.codesFor;
      Consumer<User<T>> check =
          now -> {
            if (!RecoveryCodes.state(now).equals(made)) {
              throw signInAgain();
            }
          };
      if (state.invited) {
        accounts.saveCodes(state, recoveryCodes, check);
      } else {
        try {
          recoveryCodes.save(state.userId, state.newCodes, check);
        } catch (UserException e) {
          throw e.answer();
        }
      }
      // (of the new ones there are enough)
      state.fewCodesTold = true;
      state.codesMade = again;
      // (those that came with the only factor go with it: the owner of the account who takes that away)
      if (again || marks(user).size() > 1) {
        tellOwner(state, SignInMessage.Kind.RECOVERY_CODES_MADE, null, null);
      }
    } else if (again) {
      state.aborted = true;
    }
    state.newCodes = null;
    state.codesFor = null;
    state.codesDone = true;
    return null;
  }

  private Pause fewRecoveryCodes(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.recoveryCodesLeft <= FEW) {
      if (click(step, SignInForm.FEW_RECOVERY_CODES).action() != null) {
        return ask(step, SignInForm.FEW_RECOVERY_CODES);
      }
    }
    state.fewCodesTold = true;
    return null;
  }

  /**
   * Offers a passkey at the end of a sign-in. It outlives the password: so who has a second factor has to
   * have shown it here, and a trusted browser is not enough.
   */
  private Pause offerPasskey(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (passkeys == null || cookie(NOT_NOW) != null) {
      return null;
    }
    User<T> user = users.get(state.userId);
    boolean shown = state.verified && !remembered(state) && !state.skipped;
    if (user.hasPasskey() || !shown && owesFactor(state, user) || !app.offersPasskey(state)) {
      return null;
    }
    factorFirst(state);
    PasskeyChallenge asked = askPasskey(state, PasskeyChallenge.Purpose.ADD, state.userId);
    FormInput<Values> in = readPasskey(step, SignInForm.PASSKEY_OFFER);
    if ("skip".equals(in.action())) {
      state.passkey = null;
      state.passkeyOffer = "declined";
      return null;
    }
    Pause wrong = addPasskey(step, SignInForm.PASSKEY_OFFER, in, asked);
    if (wrong == null) {
      state.passkeyOffer = "added";
      state.skipped = false;
    }
    return wrong;
  }

  private Pause stepUp(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.stepUpAsked = true;
    state.stepUpReason = app.stepUp(state);
    if (state.stepUpReason != null) {
      state.verified = false;
      if (state.enrolled) {
        state.clearNewFactor();
        state.enrolled = false;
        state.setUp = false;
        state.skipped = false;
        state.handleDone = false;
      } else {
        state.clearCode();
      }
    }
    return null;
  }

  // ── Addresses the app needs ───────────────────────────────────────────────

  private Pause askAddress(StepRun<SignInState> step, String method) {
    SignInState state = step.context();
    factorFirst(state);
    String address = address(state, method);
    if (address == null) {
      SignInForm form = method.equals(EMAIL) ? SignInForm.EMAIL : SignInForm.PHONE;
      String field = method.equals(EMAIL) ? "email" : "phone";
      state.disclosure = app.disclosure(state, method);
      Values in = read(step, form).value();
      String wrong = wrongAddress(method, in.text(field));
      if (wrong != null) {
        return wrong(step, form, field, wrong);
      }
      agree(step, form, in);
      address = plain(method, in.text(field));
    } else {
      state.disclosure = null;
    }
    addFactor(state.userId, method, address, false);
    if (method.equals(EMAIL)) {
      state.email = address;
    } else {
      state.phone = address;
    }
    sendTo(state, method, address, maySendTo(state, address));
    return null;
  }

  private String wrongAddress(String method, String typed) {
    String address = typed.strip();
    if (address.isEmpty()) {
      return text("AOOTH_ADDRESS_REQUIRED");
    }
    if (method.equals(EMAIL)) {
      return address.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+") ? null : text("AOOTH_INVALID_EMAIL_ADDRESS");
    }
    return address.replaceAll("[\\s()+.-]", "").matches("[1-9][0-9]{6,14}")
        ? null
        : text("AOOTH_INVALID_PHONE_NUMBER");
  }

  private void addFactor(String userId, String method, String value, boolean confirmed) {
    try {
      users.addFactor(userId, new SecondFactor(method, confirmed, value));
    } catch (UserException e) {
      throw e.answer();
    }
  }

  private static String newTarget(SignInState state, String address) {
    return SignInCodes.target("new", state.userId, address);
  }

  private boolean maySendTo(SignInState state, String address) {
    return codes.maySend(newTarget(state, address), state.userId, ip());
  }

  /** Sends a code to an address that is to be the user's. */
  private void sendTo(SignInState state, String method, String address, boolean may) {
    String code = codes.make(state, binding(state, address), may);
    boolean sent = may && send(SignInMessage.Kind.ADDRESS_CODE, method, address, code);
    codes.sent(state, sent, masked(method, address));
  }

  private SignInCodes.Wrong checkNew(SignInState state, Values in, String address) {
    return codes.check(
        state, in.text("code"), binding(state, address), newTarget(state, address), ip());
  }

  private Pause checkAddress(StepRun<SignInState> step, String method) {
    SignInState state = step.context();
    factorFirst(state);
    String address = method.equals(EMAIL) ? state.email : state.phone;
    FormInput<Values> in = read(step, SignInForm.CODE);
    if (in.action() != null) {
      if (in.action().equals("resend")) {
        long until = state.resendAt;
        if (until > clock.millis() || !maySendTo(state, address)) {
          return ask(step, SignInForm.CODE)
              .error(text("AOOTH_RESEND_WAIT", "seconds", codes.seconds(until)));
        }
        sendTo(state, method, address, true);
      }
      return ask(step, SignInForm.CODE);
    }
    SignInCodes.Wrong wrong = checkNew(state, in.value(), address);
    if (wrong != null) {
      return wrong(step, SignInForm.CODE, "code", text(wrong.message));
    }
    proven(step);
    addFactor(state.userId, method, address, true);
    show(state, mark(method, address));
    confirmed(state, method, address);
    if (state.factors.methods().contains(method)) {
      state.offeredProven = true;
    }
    if (state.disclosure != null) {
      app.saveDisclosure(state, method, address, state.disclosure);
    }
    state.resendAt = 0;
    state.sentTo = null;
    state.notSent = false;
    return null;
  }

  private void confirmed(SignInState state, String method, String address) {
    if (method.equals(EMAIL)) {
      users.setVerifiedEmail(state.userId, address);
      state.email = address;
      state.emailConfirmed = true;
      state.notices = address;
    } else if (method.equals(SMS)) {
      state.phone = address;
      state.phoneConfirmed = true;
    }
  }

  // ── A new second factor ───────────────────────────────────────────────────

  private static String mode(SignInState state) {
    if (state.newMode == null || state.newMode.equals("optional")) {
      // (one the app asks for in stepUp cannot be skipped)
      state.newMode =
          state.manages
              ? "manage"
              : state.factors.need() == Factors.Need.REQUIRED || state.stepUpReason != null
                  ? "required"
                  : "optional";
    }
    return state.newMode;
  }

  /** The user leaves the form without a new factor: whether that is all. */
  private static boolean leaves(SignInState state, String action) {
    String mode = mode(state);
    if (action == null) {
      return false;
    }
    if (mode.equals("manage") && action.equals("cancel")) {
      state.clearNewFactor();
      state.aborted = true;
      return true;
    }
    if (mode.equals("optional") && action.equals("skip")) {
      state.clearNewFactor();
      state.enrolled = true;
      state.skipped = state.shown == null;
      state.handleDone = true;
      state.verified = true;
      return true;
    }
    return false;
  }

  private Pause newFactor(StepRun<SignInState> step) {
    SignInState state = step.context();
    factorFirst(state);
    mode(state);
    List<String> methods = state.factors.methods();
    state.newMethods = methods;
    if (methods.isEmpty()) {
      // (nothing to offer)
      if (state.stepUpReason != null) {
        tellIgnored();
      }
      state.enrolled = true;
      state.skipped = state.shown == null;
      state.handleDone = true;
      state.verified = true;
      return null;
    }
    if (methods.size() == 1) {
      state.newMethod = methods.get(0);
    } else {
      FormInput<Values> in = read(step, SignInForm.NEW_FACTOR);
      if (leaves(state, in.action())) {
        return null;
      }
      if (in.action() != null) {
        return ask(step, SignInForm.NEW_FACTOR);
      }
      String chosen = in.value().text("method");
      if (!methods.contains(chosen)) {
        return wrong(step, SignInForm.NEW_FACTOR, "method", text("AOOTH_UNKNOWN_METHOD"));
      }
      state.newMethod = chosen;
    }
    secret(state);
    return null;
  }

  private void secret(SignInState state) {
    if (TOTP.equals(state.newMethod) && state.newSecret == null) {
      User<T> user = users.get(state.userId);
      String name = app.accountName(state, user);
      state.newSecret = Totp.secret();
      state.newUri =
          Totp.uri(state.newSecret, issuer, name == null || name.isBlank() ? user.id() : name.strip());
    }
  }

  private Pause newFactorAddress(StepRun<SignInState> step) {
    SignInState state = step.context();
    factorFirst(state);
    state.newAddress = address(state, state.newMethod);
    if (state.newAddress != null) {
      return null;
    }
    mode(state);
    FormInput<Values> in = read(step, SignInForm.NEW_FACTOR_ADDRESS);
    if (leaves(state, in.action())) {
      return null;
    }
    if (in.action() != null) {
      if (!in.action().equals("useDifferentMethod")) {
        return ask(step, SignInForm.NEW_FACTOR_ADDRESS);
      }
      state.newMethod = null;
      return null;
    }
    String typed = in.value().text("address");
    String wrong = wrongAddress(state.newMethod, typed);
    if (wrong != null) {
      return wrong(step, SignInForm.NEW_FACTOR_ADDRESS, "address", wrong);
    }
    state.newAddress = plain(state.newMethod, typed);
    return null;
  }

  private Pause newFactorSend(StepRun<SignInState> step) {
    SignInState state = step.context();
    // (that a link was handed over by whoever invites says nothing of an address)
    if (!state.inviteReturned && app.isKnown(state, state.newMethod, state.newAddress)) {
      state.addressKnown = true;
    } else {
      sendTo(state, state.newMethod, state.newAddress, maySendTo(state, state.newAddress));
    }
    return null;
  }

  /** Whether the user goes back to choose another factor; in a workflow for one factor that is the end. */
  private static boolean goesBack(SignInState state, String action) {
    if (!"useDifferentMethod".equals(action)) {
      return false;
    }
    state.clearNewFactor();
    state.aborted = state.manages;
    return true;
  }

  private Pause newFactorApp(StepRun<SignInState> step) {
    SignInState state = step.context();
    factorFirst(state);
    secret(state);
    mode(state);
    FormInput<Values> in = read(step, SignInForm.NEW_FACTOR_APP);
    if (leaves(state, in.action()) || goesBack(state, in.action())) {
      return null;
    }
    if (in.action() != null) {
      return ask(step, SignInForm.NEW_FACTOR_APP);
    }
    state.appShown = true;
    return null;
  }

  private Pause newFactorCheck(StepRun<SignInState> step) {
    SignInState state = step.context();
    factorFirst(state);
    boolean totp = TOTP.equals(state.newMethod);
    if (!totp && state.addressKnown) {
      enroll(state);
      return null;
    }
    mode(state);
    SignInForm form = SignInForm.NEW_FACTOR_CODE;
    FormInput<Values> in = read(step, form);
    if (leaves(state, in.action()) || goesBack(state, in.action())) {
      return null;
    }
    if (in.action() != null) {
      if (in.action().equals("resend")) {
        if (totp) {
          return ask(step, form).error(text("TOTP_RESEND_NOT_APPLICABLE"));
        }
        long until = state.resendAt;
        if (until > clock.millis() || !maySendTo(state, state.newAddress)) {
          return ask(step, form)
              .error(text("AOOTH_RESEND_WAIT_ANOTHER", "seconds", codes.seconds(until)));
        }
        sendTo(state, state.newMethod, state.newAddress, true);
      }
      return ask(step, form);
    }
    SignInCodes.Wrong wrong =
        !totp
            ? checkNew(state, in.value(), state.newAddress)
            : Totp.matches(state.newSecret, in.value().text("code"), clock)
                ? null
                : SignInCodes.Wrong.INVALID;
    if (wrong != null) {
      return wrong(step, form, "code", text(wrong.message));
    }
    proven(step);
    enroll(state);
    return null;
  }

  private void enroll(SignInState state) {
    boolean totp = TOTP.equals(state.newMethod);
    show(state, mark(state.newMethod, totp ? state.newSecret : state.newAddress));
    if (state.invited) {
      accounts.addFactor(
          state, new SecondFactor(state.newMethod, true, totp ? state.newSecret : state.newAddress));
      state.enrolled = true;
      state.setUp = true;
      state.verified = true;
      state.clearCode();
      return;
    }
    addFactor(state.userId, state.newMethod, totp ? state.newSecret : state.newAddress, true);
    if (!state.keepsDefault) {
      makeDefault(state.userId, state.newMethod);
    }
    if (!totp) {
      String notices = state.notices;
      confirmed(state, state.newMethod, state.newAddress);
      state.notices = notices == null && !state.manages ? state.notices : notices;
    }
    state.enrolled = true;
    state.setUp = true;
    state.verified = true;
    state.clearCode();
  }

  private Pause handle(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.handleDone = true;
    if (state.newAddress == null) {
      return null;
    }
    String field = app.fieldFor(state, state.newMethod);
    // (looked up, as a write that is refused would end the transaction of an app that has one)
    boolean taken =
        field != null
            && users
                .findByHandle(state.newAddress)
                .filter(user -> !user.id().equals(state.userId))
                .isPresent();
    if (field != null && !taken) {
      try {
        users.update(state.userId, Map.of(field, state.newAddress));
      } catch (UserException e) {
        if (e.type() != UserException.Type.ALREADY_EXISTS) {
          throw e.answer();
        }
      }
    }
    return null;
  }

  // ── The end of a sign-in ──────────────────────────────────────────────────

  /** After a new password: whoever had the old one is out. */
  private Pause endSessions(StepRun<SignInState> step) {
    sessions.revokeAll(step.context().userId);
    users.forgetDevices(step.context().userId);
    return null;
  }

  private Pause trust(StepRun<SignInState> step) {
    SignInState state = step.context();
    String ip = set.devices().sameAddress() ? ip() : null;
    state.trustedToken =
        users.trustDevice(state.userId, ip, set.devices().trustedFor(), null).token();
    return null;
  }

  /**
   * The first that is found counts. Edge, Opera and Samsung Internet call themselves Chrome as well, and
   * nearly all of them Safari; Android calls itself Linux, and an iPhone Mac OS X.
   */
  private static final List<Map.Entry<Pattern, String>> BROWSERS =
      List.of(
          Map.entry(Pattern.compile("Edg"), "Edge"),
          Map.entry(Pattern.compile("OPR/|OPT/|Opera"), "Opera"),
          Map.entry(Pattern.compile("SamsungBrowser"), "Samsung Internet"),
          Map.entry(Pattern.compile("Chrome|CriOS"), "Chrome"),
          Map.entry(Pattern.compile("Firefox|FxiOS"), "Firefox"),
          Map.entry(Pattern.compile("Safari"), "Safari"));

  private static final List<Map.Entry<Pattern, String>> SYSTEMS =
      List.of(
          Map.entry(Pattern.compile("iPad"), "iPad"),
          Map.entry(Pattern.compile("iPhone"), "iPhone"),
          Map.entry(Pattern.compile("iPod"), "iOS"),
          Map.entry(Pattern.compile("Android"), "Android"),
          Map.entry(Pattern.compile("Mac OS X|Macintosh"), "macOS"),
          Map.entry(Pattern.compile("Windows"), "Windows"),
          Map.entry(Pattern.compile("Linux"), "Linux"));

  private static String named(List<Map.Entry<Pattern, String>> names, String agent) {
    return names.stream()
        .filter(one -> one.getKey().matcher(agent).find())
        .map(Map.Entry::getValue)
        .findFirst()
        .orElse(null);
  }

  /** What the user knows a browser by, as "Firefox on Windows"; or null. */
  private static String browser() {
    String agent = request().getHeader("User-Agent");
    if (agent == null) {
      return null;
    }
    String browser = named(BROWSERS, agent);
    String system = named(SYSTEMS, agent);
    return browser == null ? system : system == null ? browser : browser + " on " + system;
  }

  private Pause terms(StepRun<SignInState> step) {
    FormInput<Values> in = read(step, SignInForm.TERMS);
    if (in.action() != null) {
      return ask(step, SignInForm.TERMS);
    }
    agree(step, SignInForm.TERMS, in.value());
    return null;
  }

  private Pause saveConsents(StepRun<SignInState> step) {
    SignInState state = step.context();
    app.save(
        state,
        state.consents.stream()
            .map(
                one ->
                    new Consent.Answer(
                        one.id(), state.accepted.contains(one.id()), one.version(), state.decidedAt))
            .toList());
    return null;
  }

  private Pause sessionLimit(StepRun<SignInState> step) {
    SignInState state = step.context();
    SessionLimit limit = app.sessionLimit(state);
    if (limit == null) {
      return null;
    }
    // (who is refused could not end a session nobody is at any more)
    int there =
        limit.refuses() ? sessions.active(state.userId) : sessions.of(state.userId).size();
    if (there < limit.most()) {
      return null;
    }
    if (limit.refuses()) {
      return ask(step, SignInForm.SESSION_LIMIT).error(text("SESSION_LIMIT_REACHED"));
    }
    if (click(step, SignInForm.SESSION_LIMIT).action() != null) {
      return ask(step, SignInForm.SESSION_LIMIT);
    }
    sessions.revokeAll(state.userId);
    return null;
  }

  /** (much can have happened since the password was checked) */
  private Pause maySignIn(StepRun<SignInState> step) {
    SignInState state = step.context();
    String why = null;
    try {
      if (state.passwordStamp != null
          && state.passwordStamp != users.get(state.userId).passwordChanged()) {
        why = "PASSWORD_CHANGED_SIGN_IN_AGAIN";
      } else {
        User<T> user = users.checkCanSignIn(state.userId);
        if (takenBack(state, user) || state.skipped && owesFactor(state, user)) {
          why = "SIGN_IN_AGAIN";
        }
      }
    } catch (UserException e) {
      why =
          e.type() == UserException.Type.LOCKED
                  && set.lockouts() != AuthProperties.Lockouts.HIDDEN
              ? "AOOTH_ACCOUNT_LOCKED"
              : "INVALID_CREDENTIALS";
    }
    if (why != null) {
      state.aborted = true;
      step.finish(Finish.done().message(Finish.Level.ERROR, text(why)));
    }
    return null;
  }

  private Pause signIn(StepRun<SignInState> step) {
    SignInState state = step.context();
    // (whom the app keeps out has not signed in yet)
    app.afterLogin(state);
    try {
      users.checkCanSignIn(state.userId);
    } catch (UserException e) {
      throw refused(403, "Forbidden", "AOOTH_ACCOUNT_CANNOT_SIGN_IN");
    }
    users.recordLogin(state.userId, false);
    if (users.knowsDevices()) {
      String token = cookie(set.devices().seenName());
      state.seen = token != null && users.isSeen(state.userId, token, set.devices().seenFor());
      if (!state.seen) {
        Device device =
            users.seeDevice(
                state.userId, null, set.devices().seenFor(), browser(), set.devices().seenMost());
        token = device.token();
      }
      state.seenToken = token;
    }
    String page = app.goesTo(state);
    Finish finish;
    if (page == null) {
      finish = started(state);
    } else {
      finish = Finish.done().go(Go.to(page, "finalize-redirect"));
      started(state, finish);
    }
    if (!state.firstLogin && !state.seen && state.notices != null && app.tellsNewDevice(state)) {
      send(SignInMessage.Kind.NEW_DEVICE, EMAIL, state.notices, null);
    }
    step.finish(finish);
    return null;
  }

  Finish started(SignInState state) {
    Map<String, Object> out = new LinkedHashMap<>();
    Finish finish = Finish.with(out);
    Tokens tokens = started(state, finish);
    out.put("userId", state.userId);
    out.put("accessExpiresAt", tokens.accessExpiresAt());
    if (tokens.refresh() != null) {
      out.put("refreshExpiresAt", tokens.refreshExpiresAt());
    }
    if (set.tokensInBody()) {
      out.put("accessToken", tokens.access());
      if (tokens.refresh() != null) {
        out.put("refreshToken", tokens.refresh());
      }
    }
    return finish;
  }

  /** Starts a session, and gives its cookies to the browser when all is done. */
  private Tokens started(SignInState state, Finish finish) {
    String ip = ip();
    Tokens tokens =
        sessions.start(
            state.userId,
            app.session(state)
                .about("ip", ip.isEmpty() ? null : ip)
                .about("userAgent", request().getHeader("User-Agent")));
    // (whoever changed the password or ended the account has ended its sessions: this one came too
    // late for that)
    User<T> user = users.find(state.userId).orElse(null);
    boolean proven =
        state.passwordStamp != null || state.shown != null || state.passkeySignIn != null;
    boolean changed =
        user != null
            && state.passwordStamp != null
            && state.passwordStamp != user.passwordChanged();
    if (user == null
        || changed
        || !user.active()
        || users.isLockedByHand(user)
        || proven && takenBack(state, user)) {
      sessions.look(tokens.access()).ifPresent(one -> sessions.endSession(one.userId(), one.sessionId()));
      throw changed ? refused(410, "Gone", "PASSWORD_CHANGED_SIGN_IN_AGAIN") : signInAgain();
    }
    cookies.of(request(), tokens).forEach(finish::cookie);
    device(finish, set.devices().trustedName(), state.trustedToken, set.devices().trustedFor());
    device(finish, set.devices().seenName(), state.seenToken, set.devices().seenFor());
    device(finish, NOT_NOW, "declined".equals(state.passkeyOffer) ? "1" : null, NOT_NOW_FOR);
    return tokens;
  }

  private void device(Finish finish, String name, String token, Duration time) {
    if (token != null) {
      finish.cookie(cookies.of(name, token, "/", time));
    }
  }

  // ── A user who is signed in ───────────────────────────────────────────────

  private Pause own(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.userId = session().userId();
    state.own = true;
    if (step.flow().equals(AtSignIn.FACTORS)) {
      // (the steps that follow do not get what came with the start)
      state.asked = typed(step.input(), "operation");
    }
    return null;
  }

  private Pause passwordChange(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.CHANGE_PASSWORD;
    User<T> user = users.get(state.userId);
    if (state.passwordFormStamp == null
        && set.passwordMinAge() != null
        && user.passwordChanged() != 0
        && clock.millis() - user.passwordChanged() < set.passwordMinAge().toMillis()) {
      step.finish(
          Finish.done()
              .message(Finish.Level.WARN, text("PASSWORD_CHANGE_TOO_RECENT"))
              .choose(
                  new Finish.Choice(
                      text("AOOTH_BACK"), Go.to(set.loginUrl(), "change-password-rate-limited"))));
      return null;
    }
    state.passwordTexts = "CHANGE_PASSWORD";
    state.tellsRules = true;
    sameForm(state, user);
    FormInput<Values> in = read(step, form);
    if (in.action() != null) {
      return ask(step, form);
    }
    String next = password(step, form, in.value());
    try {
      state.passwordStamp =
          users.changePassword(state.userId, in.value().text("currentPassword"), next);
    } catch (UserException e) {
      return switch (e.type()) {
        case LOCKED -> ask(step, form).error(text("AOOTH_ACCOUNT_LOCKED"));
        case INVALID_CREDENTIALS -> wrong(step, form, "currentPassword", text("INCORRECT_PASSWORD"));
        default -> wrong(step, form, "newPassword", text(e));
      };
    }
    if (app.endsOtherSessions(state)) {
      sessions.revokeAll(state.userId);
      users.forgetDevices(state.userId);
    } else {
      sessions.endSession(state.userId, session().sessionId());
    }
    step.finish(started(state).message(Finish.Level.SUCCESS, text("PASSWORD_CHANGED")));
    app.afterPasswordChanged(state);
    return null;
  }

  private Pause manage(StepRun<SignInState> step) {
    SignInState state = step.context();
    User<T> user = users.get(state.userId);
    state.manages = true;
    state.factors = wanted(state);
    state.fixed = List.copyOf(app.fixedFactors(state));
    List<String> has = factors(user, null).stream().map(SecondFactor::name).toList();
    state.candidates = missing(state, user);
    state.firstFactor = has.isEmpty();
    // (a session alone changes nothing: it may be the one of an open laptop)
    if (!has.isEmpty() || !state.candidates.isEmpty()) {
      state.stepUp = true;
      if (has.stream().noneMatch(state.factors.methods()::contains)) {
        state.byPassword = !user.initialPassword();
        state.byEmail = !state.byPassword && user.verifiedEmail() != null;
        if (!state.byPassword && !state.byEmail) {
          state.stepUp = false;
          state.blocked = "sign-in-again";
          state.aborted = true;
        }
      }
    }
    if (state.firstFactor) {
      // (there is no menu then, but a list of methods)
      state.newMethod =
          state.candidates.stream().filter(one -> state.asked.equals("add:" + one)).findFirst().orElse(null);
      state.asked = null;
    }
    state.newMode = "manage";
    state.keepsDefault = user.defaultFactor() != null;
    return null;
  }

  /** The methods the app offers that the user does not have. Of passkeys they can have several. */
  private static List<String> missing(SignInState state, User<?> user) {
    List<String> has = factors(user, null).stream().map(SecondFactor::name).toList();
    return state.factors.methods().stream()
        .filter(one -> one.equals(PASSKEY) ? user.passkeys().size() < Passkeys.MOST : !has.contains(one))
        .toList();
  }

  private Pause confirmSend(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (app.asksBeforeSending(state)) {
      FormInput<Values> in = click(step, SignInForm.SEND_CODE);
      if ("cancel".equals(in.action())) {
        state.aborted = true;
        return null;
      }
      if ("useDifferentMethod".equals(in.action())) {
        state.ignoreDefault = true;
        state.method = null;
        return null;
      }
      if (usesCode(step, SignInForm.SEND_CODE, in.action())) {
        return null;
      }
      if (in.action() != null) {
        return ask(step, SignInForm.SEND_CODE);
      }
    }
    state.sendConfirmed = true;
    return null;
  }

  private Pause passwordAgain(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.PASSWORD_AGAIN;
    FormInput<Values> in = read(step, form);
    if ("cancel".equals(in.action())) {
      state.aborted = true;
      return null;
    }
    if (in.action() != null) {
      return ask(step, form);
    }
    try {
      users.reauthenticate(state.userId, in.value().text("password"));
    } catch (UserException e) {
      return switch (e.type()) {
        case INVALID_CREDENTIALS -> wrong(step, form, "password", text("INCORRECT_PASSWORD"));
        case LOCKED -> ask(step, form).error(text("AOOTH_ACCOUNT_LOCKED"));
        default -> throw e;
      };
    }
    proven(step);
    state.verified = true;
    return null;
  }

  private Pause shown(StepRun<SignInState> step) {
    step.keepIn(workflows.get().once());
    step.context().stepUpDone = true;
    return null;
  }

  /** (the user could not show a second factor any more, and the app wants one) */
  private static boolean isLast(SignInState state, User<?> user) {
    return state.factors.need() == Factors.Need.REQUIRED
        && usable(state, user).stream()
                .mapToInt(one -> one.name().equals(PASSKEY) ? user.passkeys().size() : 1)
                .sum()
            <= 1;
  }

  /** The factors of a user among the methods the app offers. */
  private static List<SecondFactor> usable(SignInState state, User<?> user) {
    return factors(user, null).stream()
        .filter(one -> state.factors.methods().contains(one.name()))
        .toList();
  }

  private Pause menu(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.FACTORS;
    // (those there are now: another window may have changed them)
    User<T> user = users.get(state.userId);
    state.choices = choices(usable(state, user), user.defaultFactor());
    List<String> has = state.choices().stream().map(SignInState.Choice::kind).toList();
    state.candidates = missing(state, user);
    state.passkeys = new ArrayList<>();
    for (Passkey one : passkeys == null ? List.<Passkey>of() : user.passkeys()) {
      state.passkeys.add(Map.of("id", one.id(), "name", one.name()));
    }
    state.codesInMenu = recoveryCodes == null ? null : user.recoveryCodes();
    if (state.candidates.isEmpty() && state.fixed.containsAll(has) && recoveryCodes == null) {
      state.aborted = true;
      return null;
    }
    state.removeBlocked = isLast(state, user);
    String asked = state.asked;
    state.asked = null;
    if (asked != null && !asked.isEmpty() && choose(state, has, asked) == null) {
      return null;
    }
    FormInput<Values> in = read(step, form);
    if ("cancel".equals(in.action())) {
      state.aborted = true;
      return null;
    }
    if (in.action() != null) {
      return ask(step, form);
    }
    Refusal no = choose(state, has, in.value().text("operation"));
    if (no == null) {
      return null;
    }
    return no.atField()
        ? wrong(step, form, "operation", text(no.code()))
        : ask(step, form).error(text(no.code()));
  }

  private record Refusal(String code, boolean atField) {}

  /**
   * Takes an operation of the menu if the account allows it now.
   *
   * @param has the factors of the user
   * @return null when it is taken
   */
  private Refusal choose(SignInState state, List<String> has, String chosen) {
    if (recoveryCodes != null && chosen.equals(NEW_CODES)) {
      state.action = NEW_CODES;
      return null;
    }
    int colon = chosen.indexOf(':');
    String action = colon < 0 ? "" : chosen.substring(0, colon);
    // (`remove:passkey:` and its id)
    String[] rest = chosen.substring(colon + 1).split(":", -1);
    String target = rest[0];
    String passkey = rest.length > 1 ? rest[1] : null;
    switch (action) {
      case "add" -> {
        if (!state.candidates.contains(target)) {
          return new Refusal("AOOTH_METHOD_UNAVAILABLE", true);
        }
      }
      case "replace", "remove" -> {
        if (state.fixed.contains(target)) {
          return new Refusal("AOOTH_METHOD_NOT_CHANGEABLE", false);
        }
        if (target.equals(PASSKEY)
            ? !action.equals("remove") || state.passkeys.stream().noneMatch(one -> one.get("id").equals(passkey))
            : !has.contains(target)) {
          return new Refusal("AOOTH_UNKNOWN_METHOD", true);
        }
        if (action.equals("remove") && state.removeBlocked) {
          return new Refusal("KEEP_ONE_MFA_METHOD", false);
        }
      }
      default -> {
        return new Refusal("AOOTH_CHOOSE_OPTION", true);
      }
    }
    state.action = action;
    state.target = target;
    state.targetPasskey = action.equals("remove") && target.equals(PASSKEY) ? passkey : null;
    state.newMethod = target;
    return null;
  }

  private Pause remove(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.fixed.contains(state.target)) {
      state.blocked = "method-locked";
    } else if (isLast(state, users.get(state.userId))) {
      state.blocked = "last-required-factor";
    }
    if (state.blocked != null) {
      state.aborted = true;
      return null;
    }
    FormInput<Values> in = click(step, SignInForm.REMOVE_FACTOR);
    if ("cancel".equals(in.action())) {
      state.aborted = true;
      return null;
    }
    if (in.action() != null) {
      return ask(step, SignInForm.REMOVE_FACTOR);
    }
    // (another window may remove one at the same time)
    boolean[] last = new boolean[1];
    Predicate<User<T>> may =
        now -> {
          last[0] = isLast(state, now);
          return !last[0];
        };
    try {
      if (state.targetPasskey == null) {
        users.removeFactor(state.userId, state.target, may);
      } else if (passkeys.remove(state.userId, state.targetPasskey, false, may)) {
        // (one of them may have been opened with it)
        sessions.endOthers(state.userId, session().sessionId());
      }
    } catch (UserException e) {
      if (e.type() == UserException.Type.LAST_SIGN_IN_METHOD) {
        return ask(step, SignInForm.REMOVE_FACTOR).error(text(e));
      }
      throw e.answer();
    }
    if (last[0]) {
      state.blocked = "last-required-factor";
      state.aborted = true;
      return null;
    }
    state.removed = state.target;
    return null;
  }

  private Pause managed(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.removed != null) {
      step.finish(changed("removed", state.removed, "MFA_METHOD_REMOVED"));
    } else if (state.codesMade) {
      step.finish(
          Finish.with(Map.of("recoveryCodes", true))
              .message(Finish.Level.SUCCESS, text("RECOVERY_CODES_MADE")));
    } else if (state.enrolled) {
      boolean replaced = "replace".equals(state.action);
      step.finish(
          changed(
              replaced ? "changed" : "added",
              state.newMethod,
              replaced ? "MFA_METHOD_UPDATED" : "MFA_METHOD_ADDED"));
    } else {
      boolean none = state.candidates.isEmpty() && !state.stepUp;
      String reason = state.blocked != null ? state.blocked : none ? "no-methods-available" : "cancelled";
      String text =
          state.blocked == null
              ? none ? "ALL_MFA_METHODS_SET_UP" : "NO_MFA_CHANGES"
              : switch (state.blocked) {
                case "method-locked" -> "AOOTH_METHOD_NOT_CHANGEABLE";
                case "sign-in-again" -> "SIGN_IN_AGAIN";
                default -> "LAST_MFA_METHOD_NOT_REMOVABLE";
              };
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("added", false);
      data.put("reason", reason);
      step.finish(Finish.with(data).message(Finish.Level.INFO, text(text)));
      return null;
    }
    app.afterFactorsChanged(state);
    return null;
  }

  private Finish changed(String how, String method, String message) {
    Map<String, Object> data = new LinkedHashMap<>();
    data.put(how, true);
    data.put("method", method);
    String name = text("MFA_METHOD_" + method.toUpperCase(Locale.ROOT));
    return Finish.with(data).message(Finish.Level.SUCCESS, text(message, "method", name));
  }
}
