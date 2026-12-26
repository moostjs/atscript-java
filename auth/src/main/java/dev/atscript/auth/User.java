package dev.atscript.auth;

import dev.atscript.AtModel;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A user as they were read.
 *
 * @param <T> the model of the app, which extends {@code AoothUserCredentials}
 */
public final class User<T extends AtModel> {
  private static final String TOO_MANY = "Too many login attempts";

  private final T row;
  private final Map<String, Object> values;
  private final Map<String, Object> account;
  private final Map<String, Object> password;
  private final Map<String, Object> mfa;
  private final List<Map<String, Object>> passkeys;

  User(T row) {
    this.row = row;
    this.values = row.toMap();
    this.account = Values.map(values.get("account"));
    this.password = Values.map(values.get("password"));
    this.mfa = Values.map(values.get("mfa"));
    this.passkeys = Values.maps(values.get("passkeys"));
  }

  /** The row of the table, with the fields of the app. */
  public T row() {
    return row;
  }

  /** What stands for the user everywhere, and never changes. */
  public String id() {
    return (String) values.get("id");
  }

  public String username() {
    return (String) values.get("username");
  }

  /** Whether the user may sign in at all. */
  public boolean active() {
    return Values.is(account.get("active"));
  }

  /** Whether the user has been invited and did not accept yet. */
  public boolean invited() {
    return Values.is(account.get("pendingInvitation"));
  }

  /** The id of who has invited the user, or null. */
  public String invitedBy() {
    return Values.text(account.get("invitedBy"));
  }

  /** The mark of the link of the invitation, or null. */
  public String inviteNonce() {
    return Values.text(account.get("inviteNonce"));
  }

  /** Whether the account is locked; {@link Users#isLocked} says whether that still counts. */
  public boolean locked() {
    return Values.is(account.get("locked"));
  }

  /** When a lock ends, in milliseconds since 1970, or 0 when it stays until {@link Users#unlock}. */
  public long lockEnds() {
    return Values.number(account.get("lockEnds"));
  }

  /** When the user signed in last, in milliseconds since 1970, or 0. */
  public long lastLogin() {
    return Values.number(account.get("lastLogin"));
  }

  /** Whether the password was made by the app: the user has not set one yet. */
  public boolean initialPassword() {
    return Values.is(password.get("isInitial"));
  }

  /** When the password was changed last, in milliseconds since 1970, or 0. */
  public long passwordChanged() {
    return Values.number(password.get("lastChanged"));
  }

  /** The address the user has shown to be theirs, or null. */
  public String verifiedEmail() {
    return Values.text(account.get("verifiedEmail"));
  }

  /** The second factors, with those that are not confirmed yet. */
  public List<SecondFactor> factors() {
    return factorMaps().stream().map(SecondFactor::of).toList();
  }

  /** The name of the second factor asked for first, or null. */
  public String defaultFactor() {
    return Values.text(mfa.get("defaultMethod"));
  }

  /** Whether a code is sent without asking. */
  public boolean sendsAtOnce() {
    return Values.is(mfa.get("autoSend"));
  }

  /** Whether signing in needs a second factor: one of {@link #factors}, or a passkey. */
  public boolean hasFactor() {
    return hasPasskey() || factors().stream().anyMatch(SecondFactor::confirmed);
  }

  /** Whether the user has a passkey. */
  public boolean hasPasskey() {
    return !passkeyMaps().isEmpty();
  }

  /** The passkeys, the oldest first. */
  public List<Passkey> passkeys() {
    return passkeyMaps().stream().map(Passkey::of).toList();
  }

  /** How many {@link RecoveryCodes} the user has left. They are no second factor. */
  public int recoveryCodes() {
    return recoveryCodeHashes().size();
  }

  /** The devices that need no second factor any more. */
  public List<Device> trustedDevices() {
    return Values.maps(values.get("trustedDevices")).stream().map(Device::of).toList();
  }

  /** The devices the user has signed in from. */
  public List<Device> seenDevices() {
    return Values.maps(values.get("seenDevices")).stream().map(Device::of).toList();
  }

  // ── For Users ─────────────────────────────────────────────────────────────

  Map<String, Object> values() {
    return values;
  }

  long version() {
    return Values.number(values.get("version"));
  }

  String hash() {
    return (String) password.get("hash");
  }

  /** The hashes no new password may be of: this one and those before it. */
  List<String> hashes() {
    return Stream.concat(
            Stream.of(hash()),
            password.get("history") instanceof List<?> list
                ? list.stream().map(String.class::cast)
                : Stream.empty())
        .filter(hash -> hash != null && !hash.isEmpty())
        .toList();
  }

  List<Map<String, Object>> factorMaps() {
    return Values.maps(mfa.get("methods"));
  }

  List<Map<String, Object>> passkeyMaps() {
    return passkeys;
  }

  List<String> recoveryCodeHashes() {
    return values.get("recoveryCodes") instanceof List<?> list
        ? list.stream().map(String.class::cast).toList()
        : List.of();
  }

  List<Map<String, Object>> deviceMaps(String list) {
    return Values.maps(values.get(list));
  }

  /** Whether the user has signed up, and did not come to the end: they have no password yet. */
  public boolean unfinishedSignup() {
    return pendingSignup() && !active() && !locked();
  }

  boolean pendingSignup() {
    return Values.is(account.get("pendingSignup"));
  }

  String lockReason() {
    return Values.is(account.get("lockReason")) ? (String) account.get("lockReason") : "";
  }

  boolean lockedByAttempts() {
    return locked() && TOO_MANY.equals(lockReason());
  }

  static String tooMany() {
    return TOO_MANY;
  }

  long failedAttempts() {
    return Values.number(account.get("failedLoginAttempts"));
  }

  @Override
  public String toString() {
    return "User[" + id() + "]";
  }
}
