package dev.atscript.auth.spring;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How clients send their tokens: {@code atscript.auth.*}.
 *
 * @param cookie the cookies browsers keep them in
 * @param bearer whether an {@code Authorization: Bearer} header is taken as well, as programs send it
 */
@ConfigurationProperties("atscript.auth")
public record AuthProperties(@DefaultValue Cookies cookie, @DefaultValue("true") boolean bearer) {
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
