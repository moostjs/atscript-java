package dev.atscript.auth.spring;

import java.time.Duration;

/**
 * What a user is told by email or text message. The app writes the text.
 *
 * @param method {@code email} or {@code sms}
 * @param recipient the address or number
 * @param code for the user to type in, or null
 * @param expiresIn how long that is good, or null
 * @param language the one of the request where the app has a {@link dev.atscript.Translator}, or null
 */
public record SignInMessage(
    Kind kind, String method, String recipient, String code, Duration expiresIn, String language) {
  public enum Kind {
    /** A code to sign in with. */
    CODE,

    /** A code that shows that an address or number is the user's own. */
    ADDRESS_CODE,

    /** Someone has signed in from a device that was not seen before. */
    NEW_DEVICE
  }

  /** (without the code: who reads a log could use it) */
  @Override
  public String toString() {
    return "SignInMessage[" + kind + " by " + method + "]";
  }
}
