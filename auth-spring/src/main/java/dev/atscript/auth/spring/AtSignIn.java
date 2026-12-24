package dev.atscript.auth.spring;

import dev.atscript.AtModel;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.User;
import dev.atscript.auth.Users;
import dev.atscript.spring.Translating;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.Workflows;
import dev.atscript.workflow.spring.WorkflowSource;
import dev.atscript.workflow.spring.WorkflowSupport;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

/**
 * How users sign in: with a password, a second factor and whatever else the app wants. It has the workflows
 * of {@code @aooth/auth-moost}, for the forms of {@code @atscript/vue-aooth}; an {@link AtAuthController}
 * has their endpoints.
 *
 * <pre>{@code
 * @Component
 * class SignIn extends AtSignIn<AppUser> {
 *   @Override
 *   protected void deliver(SignInMessage message) {
 *     mail.send(message.recipient(), "Your code: " + message.code());
 *   }
 *
 *   @Override
 *   protected Factors factors(SignInState state) {
 *     return Factors.required("totp", "email");
 *   }
 * }
 * }</pre>
 *
 * <p>The methods say what the app wants, and may ask its database. Most are asked once for each sign-in,
 * when the password was right. Numbers and names are properties: {@link AuthProperties}.
 *
 * @param <T> the model of the users
 */
public abstract class AtSignIn<T extends AtModel> implements WorkflowSource {
  static final String LOGIN = "auth/login/flow";
  static final String CHANGE_PASSWORD = "auth/change-password/flow";
  static final String FACTORS = "auth/add-mfa/flow";

  private SignInFlows<T> flows;

  @Autowired
  void support(
      Users<T> users,
      Sessions sessions,
      SessionCookies cookies,
      AuthProperties properties,
      ObjectProvider<Counters> counters,
      Translating translating,
      ObjectProvider<WorkflowSupport> workflows,
      @Value("${atscript.workflow.secret:}") String secret,
      @Value("${spring.application.name:}") String name) {
    if (secret.isEmpty()) {
      throw new IllegalStateException(
          "Signing in needs a secret: set atscript.workflow.secret to what `openssl rand -hex 32` gives");
    }
    String issuer = properties.issuer() == null ? name : properties.issuer();
    flows =
        new SignInFlows<>(
            this,
            users,
            sessions,
            cookies,
            properties,
            counters.getIfAvailable(() -> new MemoryCounters(users.clock(), 50_000)),
            translating,
            workflows::getObject,
            secret,
            issuer);
  }

  @Override
  public final void addTo(Workflows.Builder workflows) {
    flows.addTo(workflows);
  }

  // ── What the app does ─────────────────────────────────────────────────────

  /** Sends an email or a text message. What it throws ends the request, and the user can try again. */
  protected abstract void deliver(SignInMessage message);

  /** Called when a user has signed in, before there is a session. What it throws keeps them out. */
  protected void afterLogin(SignInState state) {}

  protected void afterPasswordChanged(SignInState state) {}

  protected void afterFactorsChanged(SignInState state) {}

  /**
   * A form of the app's own, or more than one, before a user signs in for the first time. It is asked again
   * with what the user has sent.
   *
   * @return the form to ask for, or null to go on
   */
  protected Pause firstLogin(StepRun<SignInState> step) {
    return null;
  }

  /**
   * The app's own forms, in place of others. Each {@code extends} the one it replaces, in its {@code .as}
   * file.
   */
  protected Map<SignInForm, Class<?>> forms() {
    return Map.of();
  }

  /**
   * Called with a form that has no errors, before it is used: for the fields the app has added to it.
   *
   * @param values with passwords and codes: do not keep them in {@link SignInState#app}
   */
  protected void received(SignInState state, SignInForm form, Map<String, Object> values) {}

  // ── What the app wants ────────────────────────────────────────────────────

  protected Alternatives alternatives(SignInState state) {
    return Alternatives.none();
  }

  /** Whether a user has to choose another password before they are signed in. */
  protected boolean mustChangePassword(SignInState state, User<T> user) {
    return user.initialPassword() || flows.users.passwordExpired(user);
  }

  /** The second factors of the user. */
  protected Factors factors(SignInState state) {
    return Factors.offered("sms", "email", "totp");
  }

  /** Second factors the user can neither remove nor replace, by their names. */
  protected List<String> fixedFactors(SignInState state) {
    return List.of();
  }

  /** Whether a browser with a second factor shown in it needs none for some time. */
  protected TrustDevices trust(SignInState state) {
    return TrustDevices.NO;
  }

  /** Whether the user needs an email address they have shown to be theirs. */
  protected boolean needsEmail(SignInState state) {
    return false;
  }

  /** Whether the user needs a phone number they have shown to be theirs. */
  protected boolean needsPhone(SignInState state) {
    return false;
  }

  /**
   * The address or number to use for a user, where the app does not let them choose it; null for one they
   * type in.
   *
   * @param method {@code email} or {@code sms}
   */
  protected String addressOf(SignInState state, String method) {
    return null;
  }

  /** Whether an address for a second factor needs no code, as one the app has checked itself. */
  protected boolean isKnown(SignInState state, String method, String address) {
    return false;
  }

  /**
   * The field of the user that takes the address of a new second factor, for them to sign in with; null for
   * none. When someone else has it already, nothing happens.
   */
  protected String fieldFor(SignInState state, String method) {
    return null;
  }

  /**
   * Whether a user who has shown a second factor needs to show one again, as when they sign in from an
   * unusual place. A browser that is trusted is not enough then.
   *
   * @return the reason, or null
   */
  protected String stepUp(SignInState state) {
    return null;
  }

  /** What a user agrees to who gives an address, or null. */
  protected String disclosure(SignInState state, String method) {
    return flows.text(method.equals("sms") ? "OTP_DISCLOSURE_PHONE" : "OTP_DISCLOSURE_EMAIL");
  }

  /** Notes that a user has read the {@link #disclosure}. */
  protected void saveDisclosure(SignInState state, String method, String address, String text) {}

  /** What the user has not agreed to yet. */
  protected List<Consent> consents(SignInState state) {
    return List.of();
  }

  /** Keeps what a user has agreed to, and what not. */
  protected void save(SignInState state, List<Consent.Answer> answers) {
    throw new IllegalStateException(getClass().getName() + " asks for consents and does not save them");
  }

  /** In how many places the user may be signed in, or null for no limit. */
  protected SessionLimit sessionLimit(SignInState state) {
    return null;
  }

  /** Whether the user gets a message when someone has signed in from a device that was not seen before. */
  protected boolean tellsNewDevice(SignInState state) {
    return false;
  }

  /** The page the browser goes to, or null to leave that to the page with the form. */
  protected String goesTo(SignInState state) {
    return null;
  }

  /** What the authenticator app calls the account. */
  protected String accountName(SignInState state, User<T> user) {
    return user.username();
  }

  /** Whether the user is asked before a code is sent, when they are signed in and change their factors. */
  protected boolean asksBeforeSending(SignInState state) {
    return true;
  }

  /** Whether a user who changes their password is signed out everywhere else. */
  protected boolean endsOtherSessions(SignInState state) {
    return true;
  }

  /** What is special about the session the user gets, as fields of the app in it. */
  protected Sessions.Grant session(SignInState state) {
    return new Sessions.Grant();
  }
}
