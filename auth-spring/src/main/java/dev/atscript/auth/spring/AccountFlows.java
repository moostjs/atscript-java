package dev.atscript.auth.spring;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.SecondFactor;
import dev.atscript.auth.Session;
import dev.atscript.auth.User;
import dev.atscript.auth.UserException;
import dev.atscript.auth.Users;
import dev.atscript.db.RequestException;
import dev.atscript.workflow.Finish;
import dev.atscript.workflow.Flow;
import dev.atscript.workflow.FormInput;
import dev.atscript.workflow.Go;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.Workflows;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/** The steps for those who have no password: they have forgotten it, sign up, or are invited. */
final class AccountFlows<T extends AtModel> {
  private static final Pattern NUMBER = Pattern.compile("\\+[0-9().-]+");
  private static final String EMAIL = SecondFactor.EMAIL;
  private static final String SMS = SecondFactor.SMS;
  private static final String LINKS = "atscript-auth-link";
  private static final String BROWSER = "aooth_magic_link";

  private static final SecureRandom RANDOM = new SecureRandom();

  /**
   * A link that is to be sent.
   *
   * @param to null when nobody gets it. Who asked is told the same
   * @param returned whether who asked gets it, to hand it over
   */
  private record Link(
      SignInMessage.Kind kind, String page, String to, Duration time, String userId, boolean returned) {}

  /** Where a code for a recovery goes. */
  private record Account<T extends AtModel>(User<T> user, String method, String address) {
    String binding() {
      return user.id() + "|" + address;
    }
  }

  private final SignInFlows<T> flows;
  private final AtSignIn<T> app;
  private final Users<T> users;
  private final AuthProperties set;
  private final Counters counters;
  private final SignInCodes codes;

  AccountFlows(
      SignInFlows<T> flows,
      AtSignIn<T> app,
      Users<T> users,
      AuthProperties set,
      Counters counters,
      SignInCodes codes) {
    this.flows = flows;
    this.app = app;
    this.users = users;
    this.set = set;
    this.counters = counters;
    this.codes = codes;
  }

  void addTo(Workflows.Builder out) {
    out.flow(AtSignIn.RECOVERY, recovery())
        .flow(AtSignIn.SIGN_UP, signUp())
        .flow(AtSignIn.INVITATION, invitation());
    flows.step(out, "link", this::link);
    flows.step(out, "link-sent", this::sendLink);
    flows.step(out, "link-opened", this::linkOpened);
    flows.step(out, "link-login", this::linkLogin);
    flows.step(out, "recover", this::recover);
    flows.step(out, "recovery-way", this::recoveryWay);
    flows.step(out, "link-recovery", this::linkRecovery);
    flows.step(out, "reset", this::reset);
    flows.step(out, "prove", this::prove);
    flows.step(out, "proved", this::proved);
    flows.step(out, "consents", this::consents);
    flows.step(out, "recovered", this::recovered);
    flows.step(out, "sign-up", this::signUp);
    flows.step(out, "new-user", this::newUser);
    flows.step(out, "signed-up", this::signedUp);
    flows.step(out, "invite", this::invite);
    flows.step(out, "send-invitation", this::sendInvitation);
    flows.step(out, "invited", this::invited);
    flows.step(out, "username", this::username);
    flows.step(out, "accept", this::accept);
    flows.step(out, "accepted", this::accepted);
  }

  // ── The workflows ─────────────────────────────────────────────────────────

  private static void proof(SignInFlows.Steps steps) {
    steps.loop(
        state -> !state.verified && !state.aborted,
        round -> round.step("prove", state -> !state.codeSent()).step("proved"));
  }

  private static Flow<SignInState> recovery() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new SignInFlows.Steps(out)
        .step("recover")
        .endIf(state -> state.aborted)
        .step("recovery-way", state -> state.recovery == RecoveryWay.CHOICE)
        .when(
            state -> state.recovery == RecoveryWay.LINK,
            link -> link.step("link-sent").step("link-opened").step("link-recovery"))
        .endIf(state -> state.aborted)
        .step("reset")
        .when(state -> true, AccountFlows::proof)
        .step("consents")
        .step("new-password")
        .step("end-sessions")
        .step("save-consents", state -> state.decidedAt != 0)
        .step("recovered");
    return out;
  }

  private static Flow<SignInState> signUp() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new SignInFlows.Steps(out)
        .step("sign-up")
        .endIf(state -> state.typed == null)
        .when(state -> true, AccountFlows::proof)
        .step("new-user")
        .endIf(state -> state.userId == null)
        .step("consents")
        .step("new-password")
        .step("accept")
        .step("save-consents", state -> state.decidedAt != 0)
        .step("first-login")
        .step("signed-up");
    return out;
  }

  private static Flow<SignInState> invitation() {
    Flow<SignInState> out = Flow.of(SignInState.class);
    new SignInFlows.Steps(out)
        .step("invite")
        .step("send-invitation")
        .step("invited")
        .endIf(state -> state.aborted)
        .step("username", state -> !state.usernameChosen)
        .step("consents")
        .step("new-password")
        .step("only-factor")
        .when(state -> true, SignInFlows::secondFactor)
        .step("first-login")
        .step("accept")
        .step("save-consents", state -> state.decidedAt != 0)
        .step("handle", state -> state.enrolled && !state.handleDone)
        .step("accepted");
    return out;
  }

  // ── Links ─────────────────────────────────────────────────────────────────

  /** Sends the links, when the state they go on with is kept. */
  Outlet links() {
    return new Outlet() {
      @Override
      public String name() {
        return LINKS;
      }

      @Override
      public boolean elsewhere() {
        return true;
      }

      @Override
      public Object tell(Pause pause, String token) {
        Link link = (Link) pause.payload();
        String url = SignInFlows.with(link.page(), "wfs", token);
        Map<String, Object> out = new LinkedHashMap<>();
        if (link.returned()) {
          Map<String, Object> data = new LinkedHashMap<>();
          data.put("inviteLink", url);
          data.put("userId", link.userId());
          out.put("outlet", "invite");
          out.put("data", data);
          return out;
        }
        boolean invites = link.kind() == SignInMessage.Kind.INVITATION;
        if (link.to() != null) {
          SignInMessage message =
              flows.message(link.kind(), EMAIL, link.to(), null, url, link.time());
          if (invites) {
            app.deliver(message);
          } else {
            app.later(() -> app.deliver(message));
          }
        }
        out.put("sent", true);
        out.put("outlet", invites ? "invite" : "email");
        return out;
      }
    };
  }

  private static String page(String page, String name) {
    if (page == null || page.isBlank()) {
      throw new IllegalStateException(
          "A link needs the page it goes to: set atscript.auth.links." + name + " to its full address");
    }
    return page;
  }

  /** The form for a link to sign in with. */
  private Pause link(StepRun<SignInState> step) {
    SignInState state = step.context();
    FormInput<SignInFlows.Values> in = flows.read(step, SignInForm.LINK);
    if (in.action() != null) {
      return flows.ask(step, SignInForm.LINK);
    }
    state.typed = in.value().text("identifier").strip();
    users.findByHandle(state.typed).ifPresent(user -> state.linkUser = user.id());
    return null;
  }

  /** (who asks is told the same, whether there is a user or not) */
  private Pause sendLink(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.linkUntil != 0) {
      return null;
    }
    boolean login = state.recovery == null;
    Duration time = set.links().time();
    String page =
        login ? page(set.links().login(), "login") : page(set.links().recovery(), "recovery");
    state.linkUntil = users.clock().millis() + time.toMillis();
    state.linkAddress = login ? loginAddress(state) : recoveryAddress(state);
    String who = state.linkUser.isEmpty() ? state.typed.toLowerCase(Locale.ROOT) : state.linkUser;
    boolean bound = login && set.links().sameBrowser();
    String key = SignInCodes.sha256((login ? "login|" : "recovery|") + who);
    // (who asks elsewhere does not keep the user from asking)
    String here = key + ":" + SignInCodes.client(SignInFlows.ip());
    boolean first =
        counters.hit("link:" + here, set.codes().resendAfter()) == 1
            && state.linkAddress != null
            && codes.within("links:" + key, SignInFlows.ip(), set.links().sent());
    if (bound) {
      String nonce = random(24);
      flows.give(BROWSER, nonce, time);
      state.linkBrowser = SignInCodes.sha256(nonce);
    }
    flows.once(step);
    return Pause.outlet(
            LINKS,
            new Link(
                login ? SignInMessage.Kind.LOGIN_LINK : SignInMessage.Kind.RECOVERY_LINK,
                page,
                first ? state.linkAddress : null,
                time,
                null,
                false),
            null,
            null,
            Map.of())
        .expiresIn(time);
  }

  static String random(int bytes) {
    byte[] out = new byte[bytes];
    RANDOM.nextBytes(out);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(out);
  }

  /** The inbox the user has shown to be theirs. */
  private static String inbox(User<?> user) {
    return user.verifiedEmail() != null
        ? user.verifiedEmail()
        : user.factors().stream()
            .filter(one -> one.confirmed() && one.name().equals(EMAIL))
            .map(SecondFactor::value)
            .findFirst()
            .orElse(null);
  }

  private String loginAddress(SignInState state) {
    try {
      return state.linkUser.isEmpty() ? null : inbox(users.checkCanSignIn(state.linkUser));
    } catch (UserException e) {
      return null;
    }
  }

  private String recoveryAddress(SignInState state) {
    Optional<User<T>> found = state.linkUser.isEmpty() ? Optional.empty() : users.find(state.linkUser);
    return found
        .filter(User::active)
        .filter(user -> users.storedHandle(user, state.typed) != null)
        .map(user -> app.recoversByFactor(state) ? inbox(user) : users.storedHandle(user, state.typed))
        .orElse(null);
  }

  /** A program that looks at links opens them as well: only the button uses one up. */
  private Pause linkOpened(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (flows.click(step, SignInForm.LINK_OPENED).action() != null) {
      return flows.ask(step, SignInForm.LINK_OPENED);
    }
    state.linkOpened = true;
    // (who has the link has no part in what follows)
    SignInFlows.proven(step);
    return null;
  }

  private static Pause dead(StepRun<SignInState> step, String text) {
    step.context().aborted = true;
    step.finish(Finish.done().message(Finish.Level.ERROR, text));
    return null;
  }

  private Pause linkLogin(StepRun<SignInState> step) {
    SignInState state = step.context();
    String dead = flows.text("AOOTH_MAGIC_LINK_INVALID");
    // (and the inbox is still that of the user)
    String address = loginAddress(state);
    if (address == null
        || !address.equals(state.linkAddress)
        || state.linkUntil < users.clock().millis()
        || state.linkBrowser != null && !sameBrowser(state.linkBrowser)) {
      return dead(step, dead);
    }
    flows.found(step, users.get(state.linkUser));
    return null;
  }

  private static boolean sameBrowser(String expected) {
    String nonce = SignInFlows.cookie(BROWSER);
    return nonce != null
        && MessageDigest.isEqual(
            SignInCodes.sha256(nonce).getBytes(StandardCharsets.UTF_8),
            expected.getBytes(StandardCharsets.UTF_8));
  }

  // ── A password that was forgotten ─────────────────────────────────────────

  private Pause recover(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (!(step.input() instanceof Map<?, ?> input
        && (input.containsKey("formData") || input.containsKey("action")))) {
      String typed = SignInFlows.request().getParameter("username");
      state.prefilled = typed == null || typed.isEmpty() ? state.prefilled : typed;
    }
    FormInput<SignInFlows.Values> in = flows.read(step, SignInForm.RECOVERY);
    if (in.action() != null) {
      if (!in.action().equals("backToLogin")) {
        return flows.ask(step, SignInForm.RECOVERY);
      }
      state.aborted = true;
      step.finish(Finish.done().go(Go.to(set.loginUrl(), "user-cancelled")));
      return null;
    }
    state.typed = in.value().text("email");
    way(step, app.recovery(state));
    return null;
  }

  private void way(StepRun<SignInState> step, RecoveryWay way) {
    SignInState state = step.context();
    state.recovery = way;
    if (way == RecoveryWay.LINK) {
      state.linkUser = users.findByHandle(state.typed).map(User::id).orElse("");
    } else if (way == RecoveryWay.CODE) {
      flows.once(step);
    }
  }

  private Pause recoveryWay(StepRun<SignInState> step) {
    FormInput<SignInFlows.Values> in = flows.read(step, SignInForm.RECOVERY_WAY);
    if (in.action() != null) {
      return flows.ask(step, SignInForm.RECOVERY_WAY);
    }
    switch (in.value().text("mode")) {
      case "magicLink" -> way(step, RecoveryWay.LINK);
      case "otp" -> way(step, RecoveryWay.CODE);
      default -> {
        return flows.wrong(step, SignInForm.RECOVERY_WAY, "mode", flows.text("AOOTH_CHOOSE_OPTION"));
      }
    }
    return null;
  }

  private Pause linkRecovery(StepRun<SignInState> step) {
    SignInState state = step.context();
    String address = recoveryAddress(state);
    if (address == null
        || !address.equals(state.linkAddress)
        || state.linkUntil < users.clock().millis()) {
      return dead(step, flows.text("AOOTH_MAGIC_LINK_INVALID"));
    }
    state.userId = state.linkUser;
    state.verified = true;
    users.setVerifiedEmail(state.userId, state.linkAddress);
    return null;
  }

  private Pause reset(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.proven = true;
    state.passwordReason = "RESET";
    return null;
  }

  /** Whose password is to be reset, and where the code goes; null when there is nobody. */
  private Account<T> account(SignInState state) {
    User<T> user = users.findByHandle(state.typed).filter(User::active).orElse(null);
    // (the database may take one address for another, and codes are counted for the one that was typed)
    String address = user == null ? null : users.storedHandle(user, state.typed);
    if (address == null) {
      return null;
    }
    if (!app.recoversByFactor(state)) {
      return new Account<>(user, EMAIL, address);
    }
    for (String method : List.of(SMS, EMAIL)) {
      for (SecondFactor one : user.factors()) {
        if (one.confirmed() && one.name().equals(method) && one.value() != null && !one.value().isEmpty()) {
          return new Account<>(user, method, one.value());
        }
      }
    }
    return null;
  }

  /** Sends a code to someone who has to show that an address is theirs. */
  private Pause prove(StepRun<SignInState> step) {
    SignInState state = step.context();
    boolean recovers = state.recovery != null;
    Account<T> account = recovers ? account(state) : null;
    boolean may = codes.maySend(target(state), null, SignInFlows.ip());
    String code = codes.make(state, binding(state, account), may);
    if (!recovers) {
      may = may && flows.send(SignInMessage.Kind.SIGN_UP_CODE, EMAIL, state.typed, code);
      codes.sent(state, may, SignInFlows.masked(EMAIL, state.typed));
      return null;
    }
    if (may && account != null) {
      SignInMessage message =
          flows.message(
              SignInMessage.Kind.RECOVERY_CODE,
              account.method(),
              account.address(),
              code,
              null,
              set.codes().time());
      app.later(() -> app.deliver(message));
    }
    // (where a code goes that is not sent to what was typed, only a user has: so it is not said)
    codes.sent(
        state,
        may,
        app.recoversByFactor(state) ? null : SignInFlows.masked(EMAIL, state.typed));
    return null;
  }

  private static String target(SignInState state) {
    return SignInCodes.target(state.recovery == null ? "sign-up" : "recovery", null, state.typed);
  }

  private static String binding(SignInState state, Account<?> account) {
    return state.recovery == null ? "|" + state.typed : account == null ? "|" : account.binding();
  }

  private Pause proved(StepRun<SignInState> step) {
    SignInState state = step.context();
    FormInput<SignInFlows.Values> in = flows.read(step, SignInForm.CODE);
    if (in.action() != null) {
      if (!in.action().equals("resend")) {
        return flows.ask(step, SignInForm.CODE);
      }
      if (state.resendAt > users.clock().millis()
          || codes.mustWait(target(state), SignInFlows.ip())) {
        return flows
            .ask(step, SignInForm.CODE)
            .error(flows.text("AOOTH_RESEND_WAIT", "seconds", codes.seconds(state.resendAt)));
      }
      state.clearCode();
      return null;
    }
    Account<T> account = state.recovery == null ? null : account(state);
    SignInCodes.Wrong wrong =
        codes.check(
            state,
            state.recovery != null && account == null ? SignInCodes.NONE : in.value().text("code"),
            binding(state, account),
            target(state),
            SignInFlows.ip());
    if (wrong != null) {
      return flows.wrong(step, SignInForm.CODE, "code", flows.text(wrong.message));
    }
    // (whoever started this and has the token does not have the code)
    SignInFlows.proven(step);
    state.verified = true;
    state.notSent = false;
    if (account != null) {
      state.userId = account.user().id();
      if (account.method().equals(EMAIL)) {
        users.setVerifiedEmail(state.userId, account.address());
      }
    }
    return null;
  }

  private Pause consents(StepRun<SignInState> step) {
    SignInState state = step.context();
    state.consents = List.copyOf(app.consents(state));
    return null;
  }

  private Pause recovered(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (app.recoveryUnlocks(state)) {
      users.unlock(state.userId);
      flows.forgetTries(state.typed);
    }
    app.afterRecovery(state);
    User<T> user = users.get(state.userId);
    // (a lock with an end is over by itself)
    if (user.locked() && user.lockEnds() == 0) {
      step.finish(
          Finish.done()
              .message(Finish.Level.WARN, flows.text("PASSWORD_UPDATED_STILL_LOCKED"))
              .choose(
                  new Finish.Choice(
                      flows.text("BACK_TO_SIGN_IN"), Go.to(set.loginUrl(), "reset-locked"))));
      return null;
    }
    // (a new password is no second factor)
    if (app.signsInAfterRecovery(state) && maySignIn(user) && !owesFactor(state, user, true)) {
      signIn(step, user, null);
      return null;
    }
    step.finish(
        Finish.done()
            .message(Finish.Level.SUCCESS, flows.text("PASSWORD_UPDATED_REDIRECTING"))
            .goAfter(
                Duration.ofSeconds(5),
                Go.to(set.loginUrl(), "reset-success"),
                flows.text("AOOTH_GO_NOW")));
    return null;
  }

  /** (a lock whose time is over goes with this) */
  private boolean maySignIn(User<T> user) {
    try {
      users.checkCanSignIn(user.id());
      return true;
    } catch (UserException e) {
      if (e.type() == UserException.Type.INACTIVE || e.type() == UserException.Type.LOCKED) {
        return false;
      }
      throw e;
    }
  }

  /** Whether a sign-in asks for a second factor, or has the user set one up: then it is done with its form. */
  private boolean owesFactor(SignInState state, User<T> user, boolean recovered) {
    Factors.Need need = app.factors(state).need();
    return need != Factors.Need.NONE
        && (SignInFlows.hasFactor(user) ? recovered : need == Factors.Need.REQUIRED);
  }

  /** @param message what the user is told, or null */
  private void signIn(StepRun<SignInState> step, User<T> user, String message) {
    SignInState state = step.context();
    state.firstLogin = user.lastLogin() == 0;
    // (whom the app keeps out has not signed in yet)
    app.afterLogin(state);
    users.recordLogin(user.id(), false);
    if (!maySignIn(users.get(user.id()))) {
      throw inactive();
    }
    Finish finish = flows.started(state);
    if (message != null) {
      finish.message(Finish.Level.SUCCESS, message);
    }
    step.finish(finish);
  }

  // ── Sign up ───────────────────────────────────────────────────────────────

  private Pause signUp(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (!app.takesSignUps(state)) {
      step.finish(Finish.done().message(Finish.Level.INFO, flows.text("SIGNUP_DISABLED")));
      return null;
    }
    state.namesThemselves = app.signsUpWithUsername(state);
    SignInForm form = state.namesThemselves ? SignInForm.SIGN_UP_USERNAME : SignInForm.SIGN_UP;
    FormInput<SignInFlows.Values> in = flows.read(step, form);
    if (in.action() != null) {
      if (!in.action().equals("backToLogin")) {
        return flows.ask(step, form);
      }
      step.finish(Finish.done().go(Go.to(set.loginUrl(), "goto-login")));
      return null;
    }
    String email = in.value().text("email");
    if (state.namesThemselves) {
      Pause wrong = takeUsername(step, form, in, email);
      if (wrong != null) {
        return wrong;
      }
      if (state.username != null && isOthersUsername(state.username)) {
        return flows.wrong(step, form, "username", flows.text("CHOOSE_USERNAME_TAKEN"));
      }
    }
    state.typed = email;
    state.proven = true;
    flows.once(step);
    return null;
  }

  /**
   * Whether a name is taken, as far as anyone may know. Until the code shows the address to be theirs, nobody
   * learns that it is an address or number of someone, or of a sign-up that did not come to its end: that
   * would tell whose it is.
   */
  private boolean isOthersUsername(String name) {
    User<T> there = users.findByHandle(name).orElse(null);
    return there != null && there.username().equalsIgnoreCase(name) && !there.unfinishedSignup();
  }

  /** @return what is wrong with it, or null */
  private Pause takeUsername(
      StepRun<SignInState> step, SignInForm form, FormInput<SignInFlows.Values> in, String email) {
    String name = username(in);
    if (name.equalsIgnoreCase(normal(email))) {
      step.context().username = null;
      return null;
    }
    if (name.isEmpty()) {
      return flows.wrong(step, form, "username", flows.text("AOOTH_ADDRESS_REQUIRED"));
    }
    if (!isUsername(name, email)) {
      return flows.wrong(step, form, "username", flows.text("USERNAME_NOT_ALLOWED"));
    }
    step.context().username = name;
    return null;
  }

  private Pause registered(StepRun<SignInState> step) {
    step.finish(
        Finish.done()
            .message(Finish.Level.INFO, flows.text("AOOTH_ALREADY_HAVE_ACCOUNT"))
            .go(Go.to(set.loginUrl(), "already-registered")));
    return null;
  }

  /** (only now, with the code, someone learns that there is an account already: it is theirs) */
  private Pause newUser(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.usernameTaken) {
      if (!users.maySignUp(state.typed)) {
        return registered(step);
      }
      FormInput<SignInFlows.Values> in = flows.read(step, SignInForm.USERNAME);
      if (in.action() != null) {
        return flows.ask(step, SignInForm.USERNAME);
      }
      Pause wrong = takeUsername(step, SignInForm.USERNAME, in, state.typed);
      if (wrong != null) {
        return wrong;
      }
      state.usernameTaken = false;
    }
    String name = !state.namesThemselves ? null : state.username == null ? state.typed : state.username;
    try {
      state.userId = users.signUp(state.typed, name, () -> app.newUser(state)).id();
    } catch (UserException e) {
      if (e.type() == UserException.Type.USERNAME_TAKEN) {
        state.usernameTaken = true;
        return flows.wrong(step, SignInForm.USERNAME, "username", flows.text("CHOOSE_USERNAME_TAKEN"));
      }
      if (e.type() != UserException.Type.ALREADY_EXISTS) {
        throw e.answer();
      }
      return registered(step);
    }
    state.newPassword = true;
    state.passwordReason = "INITIAL";
    state.factors = Factors.none();
    return null;
  }

  private static RequestException inactive() {
    return SignInFlows.refused(403, "Forbidden", "AOOTH_ACCOUNT_NOT_ACTIVE");
  }

  /** The new user signs in by themselves. */
  private void toSignIn(StepRun<SignInState> step) {
    step.finish(Finish.done().go(Go.to(set.loginUrl(), "fresh-login-required")));
  }

  private Pause signedUp(StepRun<SignInState> step) {
    SignInState state = step.context();
    app.afterSignUp(state);
    User<T> user = users.get(state.userId);
    if (!maySignIn(user)) {
      throw inactive();
    }
    if (owesFactor(state, user, false)) {
      toSignIn(step);
    } else {
      signIn(step, user, null);
    }
    return null;
  }

  // ── Invitations ───────────────────────────────────────────────────────────

  private static RequestException exists() {
    return SignInFlows.refused(409, "Conflict", "AOOTH_USER_ALREADY_EXISTS");
  }

  private static RequestException gone(String code) {
    return SignInFlows.refused(410, "Gone", code);
  }

  /** What someone who may invite others fills in. */
  private Pause invite(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.INVITATION;
    Session session = AtAuthController.signedIn();
    if (!app.mayInvite(state, session)) {
      throw SignInFlows.refused(403, "Forbidden", "AOOTH_INVITE_NOT_ALLOWED");
    }
    // (what the app has noted when the form was opened is about who did)
    if (state.inviter == null && !step.resumed()) {
      state.inviter = session.userId();
    } else if (!session.userId().equals(state.inviter)) {
      throw SignInFlows.refused(403, "Forbidden", "AOOTH_INVITE_NOT_ALLOWED");
    }
    List<String> offered = app.rolesToGive(state, session);
    state.rolesToGive = List.copyOf(offered);
    FormInput<SignInFlows.Values> in = flows.read(step, form);
    boolean resend = "resend".equals(in.action());
    if (in.action() != null && !resend || !(in.values().get("email") instanceof String email)) {
      return flows.ask(step, form);
    }
    User<T> there = users.findByHandle(email).orElse(null);
    if (there != null
        && (users.storedHandle(there, email) == null || !resend && !there.invited())) {
      return flows.wrong(step, form, "email", flows.text("AOOTH_USER_ALREADY_EXISTS"));
    }
    state.typed = email;
    if (there != null && there.invited()) {
      if (!app.invitesAgain(state, session, there, resend)) {
        return flows.wrong(step, form, "email", flows.text("INVITE_ALREADY_PENDING"));
      }
    }
    // (an invitation sent as it was takes no other roles)
    List<String> chosen = resend ? List.of() : roles(in.values().get("roles"));
    if (!state.rolesToGive.containsAll(chosen)) {
      return flows.wrong(step, form, "roles", flows.text("AOOTH_INVALID_ROLE"));
    }
    if (there != null && there.invited() && chosen.isEmpty()) {
      chosen = roles(there.row().toMap().get("roles"));
      state.roles = List.of();
      List<String> given = roles(app.newUser(state).get("roles"));
      boolean replaced = !resend && !given.isEmpty();
      // (nobody gives a role they may not give, by sending the invitation of another again)
      if (offered != AtSignIn.NO_ROLES) {
        if (!state.rolesToGive.containsAll(chosen)) {
          return flows.wrong(step, form, "roles", flows.text("AOOTH_INVALID_ROLE"));
        }
      } else if (!replaced && !session.userId().equals(there.invitedBy()) && !given.containsAll(chosen)) {
        // (the account may be more than this user would get for somebody: it has to be their own invitation,
        // or one whose roles the app gives by theirs too)
        return flows.wrong(step, form, "email", flows.text("INVITE_ALREADY_PENDING"));
      }
      if (replaced) {
        chosen = given;
      }
    }
    state.roles = chosen;
    state.inviteNonce = random(16);
    if (there == null) {
      if (resend) {
        throw gone("INVITE_CANCELLED");
      }
      state.userId = create(state, session.userId());
      return null;
    }
    Map<String, Object> account = new LinkedHashMap<>();
    account.put("inviteNonce", state.inviteNonce);
    Map<String, Object> patch = new LinkedHashMap<>();
    if (!resend) {
      patch.putAll(fields(state));
      account.put("invitedBy", session.userId());
      account.put("inviteContext", about(state));
    }
    patch.put("account", account);
    boolean again;
    try {
      again = users.refreshInvitation(there.id(), patch);
    } catch (UserException e) {
      if (e.type() == UserException.Type.NOT_FOUND) {
        throw gone("INVITE_CANCELLED");
      }
      throw e.answer();
    }
    if (!again) {
      throw exists();
    }
    state.userId = there.id();
    return null;
  }

  private static List<String> roles(Object value) {
    return value instanceof List<?> list
        ? list.stream()
            .filter(String.class::isInstance)
            .map(one -> ((String) one).strip())
            .filter(one -> !one.isEmpty())
            .distinct()
            .toList()
        : List.of();
  }

  private Map<String, Object> fields(SignInState state) {
    Map<String, Object> out = new LinkedHashMap<>(app.newUser(state));
    if (!state.roles.isEmpty()) {
      out.put("roles", state.roles);
    }
    return out;
  }

  private static String about(SignInState state) {
    return state.app().isEmpty() ? null : AtJson.write(state.app());
  }

  private String create(SignInState state, String by) {
    try {
      return users.invite(state.typed, state.inviteNonce, by, about(state), fields(state)).id();
    } catch (UserException e) {
      throw e.type() == UserException.Type.ALREADY_EXISTS ? exists() : e.answer();
    }
  }

  private Pause sendInvitation(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.inviteSent) {
      return null;
    }
    state.inviteSent = true;
    state.inviteReturned = app.returnsInvitations(state);
    // (what follows is for someone else)
    state.rolesToGive = null;
    state.inviter = null;
    flows.once(step);
    Duration time = set.links().invitationTime();
    state.inviteUntil = System.currentTimeMillis() + time.toMillis();
    return Pause.outlet(
            LINKS,
            new Link(
                SignInMessage.Kind.INVITATION,
                page(set.links().invitation(), "invitation"),
                state.typed,
                time,
                state.userId,
                state.inviteReturned),
            null,
            null,
            Map.of())
        .expiresIn(time);
  }

  /** The user of an invitation, whose link this is. */
  User<T> invited(SignInState state) {
    User<T> user = users.find(state.userId).orElseThrow(() -> gone("INVITE_CANCELLED"));
    String nonce = user.inviteNonce();
    if (nonce != null && !nonce.equals(state.inviteNonce)) {
      throw gone(nonce.equals(used(state.inviteNonce)) ? "INVITE_LINK_USED" : "INVITE_REPLACED");
    }
    return user;
  }

  /** The mark of a link that has set a password. */
  private static String used(String nonce) {
    return SignInCodes.sha256("invite-claimed:" + nonce);
  }

  private Pause invited(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (!invited(state).invited()) {
      state.aborted = true;
      step.finish(
          Finish.done()
              .message(Finish.Level.INFO, flows.text("INVITE_ALREADY_ACCEPTED"))
              .choose(
                  new Finish.Choice(
                      flows.text("GO_TO_SIGN_IN"), Go.to(set.loginUrl(), "already-accepted"))));
      return null;
    }
    state.invited = true;
    state.proven = true;
    state.firstLogin = true;
    state.newPassword = true;
    state.passwordReason = "INVITE";
    state.usernameChosen = !app.choosesUsername(state);
    state.factors = app.factors(state);
    return null;
  }

  private void stillOpen(SignInState state) {
    if (!invited(state).invited()) {
      throw gone("INVITE_ALREADY_ACCEPTED");
    }
  }

  private static String normal(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFKC).strip();
  }

  private static String username(FormInput<SignInFlows.Values> in) {
    return in.values().get("username") instanceof String name ? normal(name) : "";
  }

  /** Whether someone with this address may choose the name: not when it looks like an address or number of others. */
  private static boolean isUsername(String name, String email) {
    return !name.isEmpty()
        && name.length() <= 256
        && name.chars().noneMatch(c -> c <= ' ' || c == 127 || Character.isWhitespace(c) || Character.isSpaceChar(c))
        && (!name.contains("@") || name.equalsIgnoreCase(email))
        && !NUMBER.matcher(name).matches();
  }

  private Pause username(StepRun<SignInState> step) {
    SignInState state = step.context();
    SignInForm form = SignInForm.USERNAME;
    FormInput<SignInFlows.Values> in = flows.read(step, form);
    if (in.action() != null) {
      return flows.ask(step, form);
    }
    String name = username(in);
    stillOpen(state);
    if (!isUsername(name, state.typed)) {
      return flows.wrong(step, form, "username", flows.text("USERNAME_NOT_ALLOWED"));
    }
    Optional<User<T>> there = users.findByHandle(name);
    if (there.isPresent() && !there.get().id().equals(state.userId)) {
      return flows.wrong(step, form, "username", flows.text("CHOOSE_USERNAME_TAKEN"));
    }
    try {
      if (!users.chooseUsername(state.userId, state.inviteNonce, name)) {
        throw replaced(state);
      }
    } catch (UserException e) {
      if (e.type() == UserException.Type.ALREADY_EXISTS) {
        return flows.wrong(step, form, "username", flows.text("CHOOSE_USERNAME_TAKEN"));
      }
      throw e.answer();
    }
    state.usernameChosen = true;
    return null;
  }

  private RequestException replaced(SignInState state) {
    stillOpen(state);
    return gone("INVITE_REPLACED");
  }

  /** Sets the first password of someone invited; the link is used up with it. */
  void claim(StepRun<SignInState> step, String password) {
    SignInState state = step.context();
    if (!invited(state).invited()) {
      throw gone("INVITE_ALREADY_ACCEPTED");
    }
    String next = used(state.inviteNonce);
    OptionalLong claimed;
    try {
      claimed = users.claimInvitation(state.userId, state.inviteNonce, next, password);
    } catch (UserException e) {
      if (e.type() == UserException.Type.NOT_FOUND) {
        throw gone("INVITE_CANCELLED");
      }
      throw e;
    }
    if (claimed.isEmpty()) {
      stillOpen(state);
      throw gone("INVITE_LINK_USED");
    }
    state.passwordStamp = claimed.getAsLong();
    state.inviteNonce = next;
    // (as long as the link would have been good)
    state.expiresBy = state.inviteUntil;
    SignInFlows.proven(step);
  }

  void addFactor(SignInState state, SecondFactor factor) {
    try {
      if (!users.addInvitedFactor(state.userId, state.inviteNonce, factor, !state.keepsDefault)) {
        throw replaced(state);
      }
    } catch (UserException e) {
      throw e.type() == UserException.Type.NOT_FOUND ? gone("INVITE_CANCELLED") : e.answer();
    }
  }

  void saveCodes(SignInState state, RecoveryCodes<T> codes, Consumer<User<T>> check) {
    try {
      if (!codes.saveInvited(state.userId, state.inviteNonce, state.newCodes, check)) {
        throw replaced(state);
      }
    } catch (UserException e) {
      throw e.type() == UserException.Type.NOT_FOUND ? gone("INVITE_CANCELLED") : e.answer();
    }
  }

  /** Lets someone sign in who has signed up, or was invited. */
  private Pause accept(StepRun<SignInState> step) {
    SignInState state = step.context();
    if (state.invited) {
      if (!users.acceptInvitation(state.userId, state.inviteNonce)) {
        stillOpen(state);
        throw gone("INVITE_ALREADY_ACCEPTED");
      }
      invited(state);
    }
    // (a link that was handed over says nothing of the inbox)
    if (state.inviteReturned || !state.typed.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
      users.activate(state.userId);
    } else {
      users.activate(state.userId, state.typed);
    }
    return null;
  }

  private Pause accepted(StepRun<SignInState> step) {
    SignInState state = step.context();
    app.afterInvitation(state);
    User<T> user = users.get(state.userId);
    if (app.signsInAfterInvitation(state) && maySignIn(user)) {
      signIn(step, user, flows.text("AOOTH_ACCOUNT_CREATED"));
    } else {
      toSignIn(step);
    }
    return null;
  }

  /**
   * What the page of an invitation tells whose link is no longer good.
   *
   * @param userId the one in the link
   */
  Map<String, Object> afterwards(String userId) {
    if (userId == null || userId.isEmpty()) {
      throw SignInFlows.refused(400, "Bad Request", "AOOTH_MISSING_UID");
    }
    User<T> user = users.find(userId).orElse(null);
    if (user == null || user.invited() && user.initialPassword()) {
      throw SignInFlows.refused(404, "Not Found", "INVITE_NOT_FOUND");
    }
    Map<String, Object> message = new LinkedHashMap<>();
    message.put("level", user.invited() ? "warn" : "info");
    message.put("text", flows.text(user.invited() ? "INVITE_LINK_USED" : "INVITE_ALREADY_ACCEPTED"));
    Map<String, Object> action = new LinkedHashMap<>();
    action.put("type", "redirect");
    action.put("target", set.loginUrl());
    action.put("reason", user.invited() ? "link-used" : "already-accepted");
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("finished", true);
    out.put("message", message);
    out.put(
        "next",
        Map.of(
            "trigger", "manual",
            "primary", Map.of("label", flows.text("GO_TO_SIGN_IN"), "action", action)));
    return out;
  }
}
