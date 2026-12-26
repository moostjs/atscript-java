package dev.atscript.auth.spring;

/**
 * What the form to sign in offers beside a password. Null for what it does not.
 *
 * @param recoveryUrl the page for a password that was forgotten. It gets what the user has typed as {@code
 *     ?username=}
 * @param signupUrl the page for someone who has no account
 * @param link whether a user can have a link sent to sign in with, instead of a password
 * @param passkey whether a user can sign in with a passkey alone, where the app has {@code
 *     atscript.auth.passkeys.rp-id}
 */
public record Alternatives(String recoveryUrl, String signupUrl, boolean link, boolean passkey) {
  /** With passkeys, where the app has them. */
  public Alternatives(String recoveryUrl, String signupUrl, boolean link) {
    this(recoveryUrl, signupUrl, link, true);
  }

  /** Nothing but passkeys, where the app has them. */
  public static Alternatives none() {
    return new Alternatives(null, null, false, true);
  }
}
