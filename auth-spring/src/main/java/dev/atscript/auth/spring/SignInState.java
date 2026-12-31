package dev.atscript.auth.spring;

import com.fasterxml.jackson.annotation.JsonProperty;
import dev.atscript.auth.PasskeyChallenge;
import dev.atscript.auth.PasskeyRequest;
import dev.atscript.auth.SecondFactor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What is known of someone who signs in, or changes how they do, between the forms they fill in. It is kept
 * with the workflow.
 */
public final class SignInState {
  /** A second factor the user can choose. */
  record Choice(String kind, String methodName, String masked, boolean isDefault) {}

  // Who it is
  String userId;
  boolean firstLogin;

  /** The one of the password that was checked: with another one now, someone else may have the account. */
  Long passwordStamp;

  /** When this is over, in milliseconds, once someone has shown something; 0 before. */
  long expiresBy;

  /**
   * The second factors that were shown or set up here, as {@link SignInFlows#mark} has them: one of them has
   * to be the user's still.
   */
  List<String> shown;

  /** The passkey the user is asked for, or to add. */
  PasskeyRequest passkey;

  /** The passkey the user has signed in with, as in {@link #shown}: it is both factors. */
  String passkeySignIn;

  /** What came of the offer to add one: {@code added} or {@code declined}. */
  String passkeyOffer;

  /** Signed in already, and changing how: only the same user goes on. */
  boolean own;

  boolean aborted;

  /**
   * Who has shown an address to be theirs, and has no password or none they know: they show no second factor
   * before they choose one.
   */
  boolean proven;

  /** The address someone has typed who is not known yet. */
  String typed;

  String prefilled;
  Map<String, Object> app = new LinkedHashMap<>();

  // What was decided when the password was right
  Map<String, Object> alternatives;
  Factors factors;
  TrustDevices trust = TrustDevices.NO;
  boolean needsEmail;
  boolean needsPhone;

  // The password
  Boolean newPassword;
  String passwordReason;
  String passwordTexts;
  boolean tellsRules;
  Long passwordFormStamp;
  boolean passwordChanged;

  // A code that was sent
  String codeNonce;
  String codeDigest;
  long codeUntil;
  String codeAddress;
  String codeMethod;

  /** The second factor the code was sent to, as in {@link #shown}; or null. */
  String codeFactor;

  String sentTo;
  boolean notSent;
  int codeLength;
  long resendAt;
  Map<String, Long> resendBy = new LinkedHashMap<>();

  // A link that was sent
  RecoveryWay recovery;
  String linkUser;
  String linkAddress;
  String linkBrowser;
  long linkUntil;
  boolean linkOpened;

  // Someone who signs up
  boolean namesThemselves;
  String username;
  boolean usernameTaken;

  // An invitation
  boolean invited;
  /** Who has opened the form. */
  String inviter;

  List<String> rolesToGive;
  List<String> roles;
  String inviteNonce;

  /** When the link of the invitation is over. */
  long inviteUntil;

  boolean inviteReturned;
  boolean inviteSent;
  boolean usernameChosen;

  // The second factor
  boolean hadFactor;
  boolean verified;
  String method;
  boolean ignoreDefault;
  List<Choice> choices;

  /** The one the user wants to be asked for first, when they have shown it. */
  String wantsFirst;

  /** The user has factors, and none is one the app offers: they show one of these, and set up another. */
  boolean onlyDropped;

  boolean offeredProven;
  boolean stepUpAsked;
  String stepUpReason;

  // Recovery codes
  /** Whether the user has some, and so can show one in place of the second factor; null without them. */
  Boolean recoveryCodes;

  /** The user shows one, in place of {@link #method}. */
  boolean byRecoveryCode;

  Integer recoveryCodesLeft;
  boolean fewCodesTold;

  /** The new list on the form. None of it is good before the user has saved it. */
  List<String> newCodes;

  /** What {@link dev.atscript.auth.RecoveryCodes#state} was when the list was made: it is for that only. */
  String codesFor;

  boolean codesDone;

  /** For the menu: how many the user has. */
  Integer codesInMenu;

  boolean codesMade;

  // A new one
  String newMethod;
  String newMode;
  List<String> newMethods;
  String newAddress;
  String newSecret;
  String newUri;
  boolean appShown;
  boolean addressKnown;
  boolean enrolled;

  /** A new one was added; {@link #enrolled} is said of one that was skipped too. */
  boolean setUp;

  /** The user set up none and has shown none: {@link #verified} says only that they go on. */
  boolean skipped;

  boolean keepsDefault;
  boolean handleDone;

  // Addresses the app needs
  String email;
  boolean emailConfirmed;
  String phone;
  boolean phoneConfirmed;
  String disclosure;

  /** Where the user is told what happens to their account. */
  String notices;

  // What the user agrees to
  List<Consent> consents;
  List<String> accepted;
  long decidedAt;

  // The browser
  Boolean asksTrust;
  boolean newDevice;
  boolean remember;
  String trustedToken;
  boolean seen;
  String seenToken;

  // Changing second factors
  boolean manages;

  /** Whether the user shows who they are first: with a factor, or one of the next two. */
  boolean stepUp;

  boolean byPassword;

  /** With a code to the address the account has proven: it has no password of its own yet. */
  boolean byEmail;

  /** Whether there is no factor to change yet, only one to add. */
  boolean firstFactor;

  boolean stepUpDone;
  boolean sendConfirmed;
  List<String> candidates;
  List<String> fixed;
  boolean removeBlocked;

  /** The passkeys in the menu, each with its {@code id} and {@code name}. */
  List<Map<String, Object>> passkeys;

  /** The {@code operation} the start asked for, until the menu takes it in place of its form. Not checked. */
  String asked;

  String action;
  String target;

  /** The passkey to remove. */
  String targetPasskey;

  String removed;
  String blocked;

  /** What the forms are told: {@code @wf.context.pass 'public'}. Made anew each time, and not kept. */
  @JsonProperty("public")
  Map<String, Object> told;

  SignInState() {}

  /** The id of the user, or null before they are known. */
  public String userId() {
    return userId;
  }

  /** Whether the user has never signed in before. */
  public boolean firstLogin() {
    return firstLogin;
  }

  /** Whether the user has shown a second factor, or needs none on this device. */
  public boolean verified() {
    return verified;
  }

  /**
   * How many recovery codes the user has left, who has signed in with one because they have lost their second
   * factor; null for all others.
   */
  public Integer recoveryCodesLeft() {
    return recoveryCodesLeft;
  }

  /** Whether the user is signed in already, and changes how they do it. */
  public boolean signedIn() {
    return own;
  }

  /** The address that was typed of someone who signs up, is invited or has forgotten their password; or null. */
  public String email() {
    return linkUser != null && recovery == null ? null : typed;
  }

  /** The name someone signs up with, or null: then it is their address. */
  public String username() {
    return username;
  }

  /** The roles whoever invites someone has chosen for them. */
  public List<String> roles() {
    return roles == null ? List.of() : roles;
  }

  /** Whether the user is invited. */
  public boolean invited() {
    return invited;
  }

  /** What the app wants to remember until the user is signed in; anything that can be written as JSON. */
  public Map<String, Object> app() {
    return app;
  }

  // ── For the steps ─────────────────────────────────────────────────────────

  boolean codeSent() {
    return codeNonce != null;
  }

  void clearCode() {
    codeNonce = null;
    codeDigest = null;
    codeUntil = 0;
  }

  void clearNewFactor() {
    newMethod = null;
    newAddress = null;
    newSecret = null;
    newUri = null;
    appShown = false;
    addressKnown = false;
    passkey = null;
    clearCode();
    sentTo = null;
    notSent = false;
  }

  boolean asksConsents() {
    return consents != null && !consents.isEmpty() && decidedAt == 0;
  }

  boolean emailDue() {
    return needsEmail && !emailConfirmed;
  }

  boolean phoneDue() {
    return needsPhone && !phoneConfirmed;
  }

  /** Whether what comes next changes how the user signs in: a device that is trusted is not enough then. */
  boolean changesCredentials() {
    return Boolean.TRUE.equals(newPassword) || emailDue() || phoneDue();
  }

  boolean factorOwed() {
    return factors.need() == Factors.Need.REQUIRED
        && onlyDropped
        && !offeredProven
        && verified
        && !enrolled
        && !changesCredentials();
  }

  boolean byMessage() {
    return "sms".equals(method) || "email".equals(method);
  }

  boolean newByMessage() {
    return "sms".equals(newMethod) || "email".equals(newMethod);
  }

  List<Choice> choices() {
    return choices == null ? List.of() : choices;
  }

  // ── What the forms are told ───────────────────────────────────────────────

  /** @param password the texts of the form for a password and its rules, or null */
  Map<String, Object> told(Map<String, Object> password, Map<String, Object> messages) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (consents != null) {
      group(out, "consents", "pending", consents.stream().map(Consent::told).toList(), "decidedAt",
          decidedAt == 0 ? null : decidedAt);
    }
    if (alternatives != null) {
      out.put("altActions", alternatives);
    }
    group(out, "mfa",
        "method", verified ? null : method,
        "methodCount", verified || choices == null ? null : choices.size(),
        "enrolledMethods", choices == null ? null : choices.stream().map(SignInState::told).toList());
    group(out, "pincode",
        "sentTo", sentTo,
        "notSent", notSent ? true : null,
        "codeLength", codeLength == 0 ? null : codeLength,
        "resendAllowedAt", resendAt == 0 ? null : resendAt);
    group(out, "trust", "optIn", verified ? null : asksTrust);
    if (password != null && !password.isEmpty()) {
      out.put("password", password);
    }
    if (messages != null) {
      out.put("messages", messages);
    }
    group(out, "channel", "otpDisclosure", disclosure);
    group(out, "mfaEnroll",
        "method", newMethod,
        "mode", newMode,
        "availableTransports", newMethods,
        "secret", newSecret,
        "uri", newUri);
    group(out, "manage",
        "candidates", candidates,
        "locked", fixed,
        "passkeys", passkeys,
        "removingPasskey", passkeyName(targetPasskey),
        "removeBlocked", removeBlocked ? true : null,
        "recoveryCodes", codesInMenu);
    group(out, "recoveryCodes",
        "available", verified ? null : recoveryCodes,
        "list", verified ? newCodes : null,
        "left", verified ? recoveryCodesLeft : null);
    if (passkey != null) {
      group(out, "passkey",
          "kind", passkey.challenge().purpose() == PasskeyChallenge.Purpose.ADD ? "add" : "login",
          "options", passkey.options());
    }
    group(out, "admin", "availableRoles", rolesToGive);
    group(out, "defaults", "email", prefilled);
    if (newPassword != null) {
      out.put("newPasswordRequired", newPassword);
    }
    if (linkUntil != 0 && !linkOpened) {
      group(out, "magicLink", "account", linkAddress == null ? null : new SecondFactor("email", true, linkAddress).masked());
    }
    return out;
  }

  private String passkeyName(String id) {
    return id == null || passkeys == null
        ? null
        : passkeys.stream()
            .filter(one -> id.equals(one.get("id")))
            .map(one -> (String) one.get("name"))
            .findFirst()
            .orElse(null);
  }

  private static Map<String, Object> told(Choice choice) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("kind", choice.kind());
    out.put("methodName", choice.methodName());
    out.put("masked", choice.masked());
    out.put("isDefault", choice.isDefault());
    return out;
  }

  /** Names and values by turns, those that are null left out. */
  private static void group(Map<String, Object> out, String name, Object... entries) {
    Map<String, Object> group = new LinkedHashMap<>();
    for (int i = 0; i < entries.length; i += 2) {
      if (entries[i + 1] != null) {
        group.put((String) entries[i], entries[i + 1] instanceof List<?> list ? new ArrayList<>(list) : entries[i + 1]);
      }
    }
    if (!group.isEmpty()) {
      out.put(name, group);
    }
  }
}
