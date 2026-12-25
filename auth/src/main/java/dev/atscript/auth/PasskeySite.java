package dev.atscript.auth;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Who a site is, for passkeys.
 *
 * @param rpId the domain that passkeys are made for, as {@code shop.example}: without scheme and port. It
 *     covers its subdomains too, and never its parent. It cannot change later: every passkey there is would
 *     stop working
 * @param rpName the name of the site, which some browsers and devices show
 * @param origins where answers may come from, each compared exactly: the pages of the app, as {@code
 *     https://shop.example}, with the port when it is not the usual one, and apps of phones, as {@code
 *     android:apk-key-hash:…}. There are no patterns, on purpose: a subdomain with code of others on it
 *     could ask for a passkey too
 */
public record PasskeySite(String rpId, String rpName, List<String> origins) {
  private static final String HOST = "[a-z0-9_-]+(\\.[a-z0-9_-]+)*";
  private static final Pattern DOMAIN = Pattern.compile("(?!(.*\\.)?(\\d+|0x[0-9a-f]*)$)" + HOST);
  private static final Pattern WEB = Pattern.compile("(?i)https?:.*");
  private static final Pattern ORIGIN =
      Pattern.compile("(http(?!.*:80$)|https(?!.*:443$))://" + HOST + "(:(0|[1-9]\\d{0,4}))?");
  private static final Pattern OTHER = Pattern.compile("[^*\\s]*:[^*\\s]*");

  /** @throws IllegalArgumentException when one could never be what a browser sends */
  public PasskeySite {
    if (rpId == null || !DOMAIN.matcher(rpId).matches()) {
      throw new IllegalArgumentException(
          "The rpId of passkeys has to be a domain, as shop.example, and is " + rpId);
    }
    if (rpName == null || rpName.isEmpty()) {
      throw new IllegalArgumentException("Passkeys need the name of the site: rpName");
    }
    if (origins == null || origins.isEmpty()) {
      throw new IllegalArgumentException("Passkeys need the origins of the pages: origins");
    }
    for (String origin : origins) {
      if (!(WEB.matcher(origin).matches() ? ORIGIN : OTHER).matcher(origin).matches()) {
        throw new IllegalArgumentException(
            "The origins of passkeys have to be exact, as https://shop.example, and one is " + origin);
      }
    }
    origins = List.copyOf(origins);
  }
}
