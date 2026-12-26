package dev.atscript.auth.spring;

import java.time.Duration;

/**
 * What a user is told by email or text message. The app writes the text.
 *
 * @param method {@code email} or {@code sms}
 * @param recipient the address or number
 * @param code for the user to type in, or null
 * @param link for the user to open, or null. It is good once
 * @param expiresIn how long the code or the link is good, or null
 * @param language the one of the request where the app has a {@link dev.atscript.Translator}, or null
 * @param device for {@link Kind#NEW_DEVICE}: what the user knows it by, as {@code Firefox on Windows}; or null.
 *     For {@link Kind#PASSKEY_ADDED} the name of the passkey: free text of whoever has added it
 * @param left for {@link Kind#RECOVERY_CODE_USED}: how many recovery codes the user has left; or null
 */
public record SignInMessage(
    Kind kind,
    String method,
    String recipient,
    String code,
    String link,
    Duration expiresIn,
    String language,
    String device,
    Integer left) {
  public enum Kind {
    /** A code to sign in with. */
    CODE,

    /** A code that shows that an address or number is the user's own. */
    ADDRESS_CODE,

    /** A code for someone who has forgotten their password. */
    RECOVERY_CODE,

    /** A link for someone who has forgotten their password. */
    RECOVERY_LINK,

    /** A link to sign in with. */
    LOGIN_LINK,

    /** A code for someone who signs up. */
    SIGN_UP_CODE,

    /** A link for someone who is invited. */
    INVITATION,

    /** Someone has signed in from a device that was not seen before. */
    NEW_DEVICE,

    /** Someone has added a passkey: the user should hear of it, if it was not them. */
    PASSKEY_ADDED,

    /** Someone has signed in with a recovery code in place of the second factor. */
    RECOVERY_CODE_USED,

    /** Someone has made new recovery codes; those from before no longer work. */
    RECOVERY_CODES_MADE
  }

  /** (without the code or link: who reads a log could use it) */
  @Override
  public String toString() {
    return "SignInMessage[" + kind + " by " + method + "]";
  }
}
