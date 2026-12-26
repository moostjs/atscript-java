package dev.atscript.auth.spring;

import dev.atscript.auth.Passkeys;
import dev.atscript.auth.SecondFactor;
import java.util.List;

/**
 * The second factors of a user: {@code totp} for an authenticator app, {@code email}, {@code sms} and {@code
 * passkey}, which needs {@code atscript.auth.passkeys.rp-id}.
 *
 * @param methods those that can be set up, in the order they are shown
 */
public record Factors(Need need, List<String> methods) {
  public enum Need {
    /** Nobody is asked for one, even who has one. */
    NONE,

    /** Who has one is asked for it; others are offered to set one up. */
    OFFERED,

    /** Everyone needs one. */
    REQUIRED
  }

  private static final List<String> KNOWN =
      List.of(SecondFactor.TOTP, SecondFactor.EMAIL, SecondFactor.SMS, Passkeys.FACTOR);

  public Factors {
    methods = List.copyOf(methods);
    if (!KNOWN.containsAll(methods)) {
      throw new IllegalArgumentException("The second factors are " + KNOWN + ", and not " + methods);
    }
    if (need == Need.REQUIRED && methods.isEmpty()) {
      throw new IllegalArgumentException("A second factor is needed, and there is none to choose from");
    }
  }

  public static Factors none() {
    return new Factors(Need.NONE, List.of());
  }

  public static Factors offered(String... methods) {
    return new Factors(Need.OFFERED, List.of(methods));
  }

  public static Factors required(String... methods) {
    return new Factors(Need.REQUIRED, List.of(methods));
  }
}
