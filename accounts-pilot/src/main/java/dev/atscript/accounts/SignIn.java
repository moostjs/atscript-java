package dev.atscript.accounts;

import dev.atscript.accounts.models.AppUser;
import dev.atscript.auth.Session;
import dev.atscript.auth.spring.Alternatives;
import dev.atscript.auth.spring.AtSignIn;
import dev.atscript.auth.spring.Consent;
import dev.atscript.auth.spring.Factors;
import dev.atscript.auth.spring.RecoveryWay;
import dev.atscript.auth.spring.SignInMessage;
import dev.atscript.auth.spring.SignInState;
import dev.atscript.auth.spring.TrustDevices;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
class SignIn extends AtSignIn<AppUser> {
  private final Mailbox mailbox;
  private final Map<String, List<Consent.Answer>> agreed = new ConcurrentHashMap<>();

  SignIn(Mailbox mailbox) {
    this.mailbox = mailbox;
  }

  @Override
  protected void deliver(SignInMessage message) {
    mailbox.add(message);
  }

  @Override
  protected Factors factors(SignInState state) {
    return Factors.offered("totp", "email", "passkey");
  }

  @Override
  protected boolean offersPasskey(SignInState state) {
    return true;
  }

  @Override
  protected TrustDevices trust(SignInState state) {
    return TrustDevices.ASK;
  }

  @Override
  protected Alternatives alternatives(SignInState state) {
    return new Alternatives("/recover", "/signup", true);
  }

  @Override
  protected RecoveryWay recovery(SignInState state) {
    return RecoveryWay.CHOICE;
  }

  @Override
  protected boolean takesSignUps(SignInState state) {
    return true;
  }

  @Override
  protected List<Consent> consents(SignInState state) {
    return state.userId() == null || agreed.containsKey(state.userId())
        ? List.of()
        : List.of(
            new Consent("terms", "I accept the [terms](https://shop.example/terms)", "Please accept the terms", "1"),
            new Consent("news", "Send me news", null, null));
  }

  @Override
  protected void save(SignInState state, List<Consent.Answer> answers) {
    agreed.put(state.userId(), answers);
  }

  @Override
  protected boolean mayInvite(SignInState state, Session by) {
    return true;
  }

  @Override
  protected List<String> rolesToGive(SignInState state, Session by) {
    return List.of("editor", "viewer");
  }
}
