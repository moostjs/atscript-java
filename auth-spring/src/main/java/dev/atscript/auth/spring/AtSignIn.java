package dev.atscript.auth.spring;

import dev.atscript.AtModel;
import dev.atscript.auth.Passkeys;
import dev.atscript.auth.RecoveryCodes;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.User;
import dev.atscript.auth.Users;
import dev.atscript.spring.Translating;
import dev.atscript.workflow.Pause;
import dev.atscript.workflow.StepRun;
import dev.atscript.workflow.Workflows;
import dev.atscript.workflow.spring.WorkflowSource;
import dev.atscript.workflow.spring.WorkflowSupport;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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
  /** What an app that offers no roles answers; another empty list is that of a user who may give none. */
  static final List<String> NO_ROLES = Collections.unmodifiableList(new ArrayList<>());

  static final String LOGIN = "auth/login/flow";
  static final String CHANGE_PASSWORD = "auth/change-password/flow";
  static final String FACTORS = "auth/add-mfa/flow";

  static final String RECOVERY = "auth/recovery/flow";
  static final String SIGN_UP = "auth/signup/flow";
  static final String INVITATION = "auth/invite/start";

  private static final Logger LOG = LoggerFactory.getLogger(AtSignIn.class);

  private static final ThreadPoolExecutor LATER = threads();

  private SignInFlows<T> flows;

  @Autowired
  void support(
      Users<T> users,
      Sessions sessions,
      SessionCookies cookies,
      AuthProperties properties,
      ObjectProvider<Counters> counters,
      ObjectProvider<Passkeys<T>> passkeys,
      ObjectProvider<RecoveryCodes<T>> recoveryCodes,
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
            passkeys.getIfAvailable(),
            recoveryCodes.getIfAvailable(),
            translating,
            workflows::getObject,
            secret,
            issuer);
  }

  private static ThreadPoolExecutor threads() {
    ThreadPoolExecutor out =
        new ThreadPoolExecutor(
            2,
            2,
            30,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(10_000),
            work -> {
              Thread thread = new Thread(work, "atscript-sign-in");
              thread.setDaemon(true);
              return thread;
            });
    out.allowCoreThreadTimeOut(true);
    return out;
  }

  AccountFlows<T> accounts() {
    return flows.accounts;
  }

  @Override
  public final void addTo(Workflows.Builder workflows) {
    flows.addTo(workflows);
  }

  // ── What the app does ─────────────────────────────────────────────────────

  /**
   * Sends an email or a text message. What it throws goes to the log, and the user reads that the code was
   * not sent, and can ask for another one. For an invitation it goes to whoever invites.
   */
  protected abstract void deliver(SignInMessage message);

  /**
   * Sends a message to someone who has only typed a name or an address. Nobody waits for it: how long that
   * takes, or an error, would tell whether there is such a user. It runs in another thread, without the
   * request; an app with a queue for its messages gives it to that.
   */
  protected void later(Runnable sending) {
    try {
      LATER.execute(
          () -> {
            try {
              sending.run();
            } catch (RuntimeException | Error e) {
              LOG.error("A message for someone who signs in was not sent", e);
            }
          });
    } catch (RejectedExecutionException e) {
      LOG.error("A message for someone who signs in was not sent: too many wait", e);
    }
  }

  /** Called when a user has signed in, before there is a session. What it throws keeps them out. */
  protected void afterLogin(SignInState state) {}

  protected void afterPasswordChanged(SignInState state) {}

  protected void afterFactorsChanged(SignInState state) {}

  /** Called when a user has chosen a new password for one they had forgotten. */
  protected void afterRecovery(SignInState state) {}

  /** Called when someone has signed up, before they are signed in. */
  protected void afterSignUp(SignInState state) {}

  /** Called when someone has accepted their invitation, before they are signed in. */
  protected void afterInvitation(SignInState state) {}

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

  /**
   * The second factors of the user. Leave {@code passkey} in as long as users have passkeys: these count as
   * a second factor, and are asked for.
   */
  protected Factors factors(SignInState state) {
    return flows.hasPasskeys()
        ? Factors.offered("sms", "email", "totp", Passkeys.FACTOR)
        : Factors.offered("sms", "email", "totp");
  }

  /**
   * Whether someone who has signed in with a password is offered to add a passkey. Asked only of a user who
   * has none, has not said "not now" in this browser within 30 days, and has shown their second factor if
   * they have one.
   */
  protected boolean offersPasskey(SignInState state) {
    return false;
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
    return state.email() == null ? user.username() : state.email();
  }

  /** Whether the user is asked before a code is sent, when they are signed in and change their factors. */
  protected boolean asksBeforeSending(SignInState state) {
    return true;
  }

  /** Whether a user who changes their password is signed out everywhere else. */
  protected boolean endsOtherSessions(SignInState state) {
    return true;
  }

  // ── A password that was forgotten ─────────────────────────────────────────

  /** How someone who has forgotten their password shows who they are. */
  protected RecoveryWay recovery(SignInState state) {
    return RecoveryWay.CODE;
  }

  /**
   * Whether a code or link goes to the confirmed second factor of the user, by text message if they have
   * that, and not to the address they type: for users who sign in with a name.
   */
  protected boolean recoversByFactor(SignInState state) {
    return false;
  }

  /** Whether a new password ends a lock of the account as well. */
  protected boolean recoveryUnlocks(SignInState state) {
    return false;
  }

  /** Whether a user is signed in with their new password at once, if they have no second factor. */
  protected boolean signsInAfterRecovery(SignInState state) {
    return false;
  }

  // ── New users ─────────────────────────────────────────────────────────────

  /** Whether anyone can sign up. */
  protected boolean takesSignUps(SignInState state) {
    return false;
  }

  /** Whether someone who signs up chooses a name to sign in with; else that is their address. */
  protected boolean signsUpWithUsername(SignInState state) {
    return false;
  }

  /**
   * The fields of the app of someone who signs up or is invited: {@link SignInState#email} is their address,
   * {@link SignInState#username} the name they sign up with, {@link SignInState#roles} what whoever invites
   * them has chosen.
   */
  protected Map<String, Object> newUser(SignInState state) {
    return Map.of();
  }

  /**
   * Whether this user may invite others.
   *
   * @param by their session
   */
  protected boolean mayInvite(SignInState state, Session by) {
    return false;
  }

  /**
   * The roles this user may give to someone they invite; they go to the field {@code roles} of the new user.
   * Who may not give all roles of someone invited already cannot send that invitation again.
   *
   * <p>An app without this method offers no roles: nobody can choose one, and those that {@link #newUser}
   * gives stay when an invitation is sent again. Only whoever invited first, or someone whose own invitation
   * would get these roles from {@link #newUser}, can do that.
   *
   * @param by their session
   */
  protected List<String> rolesToGive(SignInState state, Session by) {
    return NO_ROLES;
  }

  /**
   * Whether someone who is invited already gets another link; the one they have is good no more. An app
   * whose users are apart from each other says no for those invited elsewhere: see {@link User#invitedBy}.
   *
   * @param by the session of the user who invites them now
   * @param same whether the invitation is sent as it was; else it has the fields and roles of now
   */
  protected boolean invitesAgain(SignInState state, Session by, User<T> invited, boolean same) {
    return true;
  }

  /**
   * Whether the user who invites someone gets the link, to hand it over themselves, and no message is sent.
   * The address of the new user counts as not verified then.
   */
  protected boolean returnsInvitations(SignInState state) {
    return false;
  }

  /** Whether someone who is invited chooses a name to sign in with; else that is their address. */
  protected boolean choosesUsername(SignInState state) {
    return false;
  }

  /** Whether someone who has accepted their invitation is signed in at once. */
  protected boolean signsInAfterInvitation(SignInState state) {
    return true;
  }

  /** What is special about the session the user gets, as fields of the app in it. */
  protected Sessions.Grant session(SignInState state) {
    return new Sessions.Grant();
  }
}
