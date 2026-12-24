package dev.atscript.auth.spring;

/**
 * What the form to sign in offers beside a password. Null for what it does not.
 *
 * @param recoveryUrl the page for a password that was forgotten. It gets what the user has typed as {@code
 *     ?username=}
 * @param signupUrl the page for someone who has no account
 * @param link whether a user can have a link sent to sign in with, instead of a password
 */
public record Alternatives(String recoveryUrl, String signupUrl, boolean link) {
  public static Alternatives none() {
    return new Alternatives(null, null, false);
  }
}
