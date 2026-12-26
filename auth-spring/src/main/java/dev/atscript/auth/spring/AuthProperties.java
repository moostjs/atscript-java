package dev.atscript.auth.spring;

import dev.atscript.auth.PasskeySite;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How users sign in, and how clients send their tokens: {@code atscript.auth.*}.
 *
 * @param cookie the cookies browsers keep their tokens in
 * @param bearer whether an {@code Authorization: Bearer} header is taken as well, as programs send it
 * @param tokensInBody whether signing in answers with the tokens as well, for a program that has no
 *     cookies. Scripts of a page can read them there: leave it out for browsers
 * @param loginUrl the page with the form to sign in
 * @param issuer the name of the app in an authenticator app; {@code spring.application.name} by default
 * @param lockouts what someone who tries passwords is told of locked accounts
 * @param passwordMinAge how long a password has to stay before the user may change it, or null
 * @param codes the codes sent by email and text message
 * @param devices the browsers users sign in from
 * @param links the links sent by email
 * @param passkeys who the site is for passkeys; without it there are none
 * @param recoveryCodes whether users get one-time codes for the day when their second factor is lost
 */
@ConfigurationProperties("atscript.auth")
public record AuthProperties(
    @DefaultValue Cookies cookie,
    @DefaultValue("true") boolean bearer,
    @DefaultValue("false") boolean tokensInBody,
    @DefaultValue("/login") String loginUrl,
    String issuer,
    @DefaultValue("alike") Lockouts lockouts,
    Duration passwordMinAge,
    @DefaultValue Codes codes,
    @DefaultValue Devices devices,
    @DefaultValue Links links,
    Passkeys passkeys,
    @DefaultValue("false") boolean recoveryCodes) {
  /** What someone who tries passwords is told of a locked account. */
  public enum Lockouts {
    /**
     * That it is locked, and after as many tries the same of accounts that do not exist: so nobody learns
     * which do. (Only one the app has locked itself reads so at the first try.)
     */
    ALIKE,

    /** That the name or the password is wrong. */
    HIDDEN,

    /** That it is locked. Who tries names learns this way which exist. */
    TOLD
  }

  /**
   * The codes.
   *
   * @param length how many digits
   * @param time how long one is good
   * @param resendAfter how long it takes until another one can be asked for
   * @param attempts how often one can be tried
   * @param wrong how many wrong ones one client may send for one address within {@code window}
   * @param wrongOverall the same for all clients together
   * @param sent how many are sent to one address within {@code window}
   * @param sentToUser how many are sent to one user within an hour, whatever the address
   * @param window the time these are counted in
   */
  public record Codes(
      @DefaultValue("6") int length,
      @DefaultValue("5m") Duration time,
      @DefaultValue("60s") Duration resendAfter,
      @DefaultValue("5") int attempts,
      @DefaultValue("10") int wrong,
      @DefaultValue("100") int wrongOverall,
      @DefaultValue("10") int sent,
      @DefaultValue("10") int sentToUser,
      @DefaultValue("1h") Duration window) {
    public Codes {
      if (length < 4 || length > 12) {
        throw new IllegalArgumentException("atscript.auth.codes.length must be from 4 to 12");
      }
    }
  }

  /**
   * The browsers.
   *
   * @param trustedName the cookie of one that needs no second factor
   * @param trustedFor how long it needs none
   * @param sameAddress whether it needs one again when its address has changed
   * @param seenName the cookie of one the user has signed in from before
   * @param seenFor how long that is remembered, from the last time
   * @param seenMost how many are remembered of each user
   */
  public record Devices(
      @DefaultValue("aooth_trusted_device") String trustedName,
      @DefaultValue("1d") Duration trustedFor,
      @DefaultValue("false") boolean sameAddress,
      @DefaultValue("aooth_trusted_device_seen") String seenName,
      @DefaultValue("180d") Duration seenFor,
      @DefaultValue("5") int seenMost) {}

  /**
   * The links. Each goes to a page of the app with the form of the workflow, that gets {@code ?wfs=}, and is
   * written in full, as {@code https://shop.example/invitation}.
   *
   * @param login the page for a link to sign in with
   * @param recovery the page for a password that was forgotten
   * @param invitation the page for someone who is invited
   * @param time how long links are good, but invitations
   * @param invitationTime how long an invitation is good
   * @param sent how many links to sign in with, and how many for a password that was forgotten, are sent to
   *     one user within {@code codes.window}
   * @param sameBrowser whether a link to sign in works only in the browser that has asked for it
   */
  public record Links(
      String login,
      String recovery,
      String invitation,
      @DefaultValue("15m") Duration time,
      @DefaultValue("7d") Duration invitationTime,
      @DefaultValue("10") int sent,
      @DefaultValue("false") boolean sameBrowser) {}

  /**
   * Passkeys.
   *
   * @param rpId the domain they are made for, as {@code shop.example}. It covers its subdomains too. Every
   *     passkey is bound to it: with another one all stop working
   * @param rpName the name of the site, which some browsers and devices show; the {@code issuer} by default
   * @param origins the addresses of the pages with the form, as {@code https://shop.example}, each compared
   *     exactly; {@code https://} and the domain by default
   */
  public record Passkeys(String rpId, String rpName, List<String> origins) {
    PasskeySite site(String name) {
      if (rpId == null) {
        throw new IllegalStateException("Passkeys need atscript.auth.passkeys.rp-id: the domain of the site");
      }
      return new PasskeySite(
          rpId,
          rpName == null ? name : rpName,
          origins == null || origins.isEmpty() ? List.of("https://" + rpId) : origins);
    }
  }

  /**
   * The cookies.
   *
   * @param name that of the access token
   * @param refreshName that of the refresh token, which is sent only to the endpoint that takes it
   * @param secure whether only HTTPS carries them; browsers count {@code localhost} as such
   * @param sameSite {@code Lax}, {@code Strict} or {@code None}
   * @param domain for an app on several subdomains, or null
   * @param persistent whether they stay when the browser is closed
   */
  public record Cookies(
      @DefaultValue("aooth_session") String name,
      @DefaultValue("aooth_refresh") String refreshName,
      @DefaultValue("true") boolean secure,
      @DefaultValue("Lax") String sameSite,
      String domain,
      @DefaultValue("false") boolean persistent) {}
}
