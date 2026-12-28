package dev.atscript.auth;

import dev.atscript.db.RequestException;
import dev.atscript.db.Translation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Why something cannot be done with a user. */
public final class UserException extends RuntimeException {
  /** The reasons, with the codes clients and translators know them by. */
  public enum Type {
    NOT_FOUND("NOT_FOUND", "Not found"),
    ALREADY_EXISTS("AOOTH_USER_ALREADY_EXISTS", "User already exists"),
    USERNAME_TAKEN("CHOOSE_USERNAME_TAKEN", "This username is taken"),
    LOCKED("AOOTH_USER_LOCKED", "Account is locked"),
    INACTIVE("AOOTH_USER_INACTIVE", "Account is not active"),
    INVALID_CREDENTIALS("INVALID_CREDENTIALS", "Invalid credentials"),
    POLICY_VIOLATION("AOOTH_USER_POLICY_VIOLATION", "Password does not meet policy requirements"),
    PASSWORD_IN_HISTORY("PASSWORD_IN_HISTORY", "Password was recently used"),
    MFA_INVALID("MFA_INVALID", "Invalid MFA code"),
    MFA_NOT_CONFIGURED("MFA_NOT_CONFIGURED", "MFA method is not configured"),
    PASSKEY_INVALID("PASSKEY_INVALID", "This passkey was not accepted. Please try again."),
    PASSKEY_EXPIRED("PASSKEY_EXPIRED", "This took too long. Please try again."),
    PASSKEY_ALREADY_ADDED("PASSKEY_ALREADY_ADDED", "This passkey is already added"),
    PASSKEY_LIMIT_REACHED("PASSKEY_LIMIT_REACHED", "Too many passkeys. Remove one first."),
    PASSKEY_NOT_FOUND("PASSKEY_NOT_FOUND", "Passkey not found"),
    LAST_SIGN_IN_METHOD(
        "LAST_SIGN_IN_METHOD",
        "Cannot remove your only sign-in method. Set a password first, or link another provider."),
    BUSY("AOOTH_USER_CAS_EXHAUSTED", "Update conflict — please retry");

    private final String code;
    private final String message;

    Type(String code, String message) {
      this.code = code;
      this.message = message;
    }
  }

  private final Type type;
  private final transient Map<String, Object> details;

  UserException(Type type) {
    this(type, type.message, Map.of());
  }

  UserException(Type type, Map<String, Object> details) {
    this(type, type.message, details);
  }

  UserException(Type type, String message, Map<String, Object> details) {
    super(message);
    this.type = type;
    this.details = details;
  }

  public Type type() {
    return type;
  }

  /** The code of the message. */
  public String code() {
    return type.code;
  }

  /** The message in a language: for a refused password, why it was. */
  public String text(Translation translation) {
    if (type == Type.POLICY_VIOLATION) {
      List<String> reasons = new ArrayList<>();
      boolean translated = false;
      for (Object one : (List<?>) details().get("policies")) {
        Map<String, Object> rule = Values.map(one);
        if (Boolean.TRUE.equals(rule.get("passed"))) {
          continue;
        }
        String message = (String) rule.get("errorMessage");
        String text =
            message == null
                ? null
                : translation.message(
                    rule.get("code") instanceof String code ? code : message, message, Values.map(rule.get("params")));
        reasons.add(text);
        translated |= text != null && !text.equals(message);
      }
      if (translated && !reasons.contains(null)) {
        return String.join("; ", reasons);
      }
    }
    return translation.message(code(), getMessage(), Map.of());
  }

  /**
   * More about it: {@code lockEnds} for a lock, in milliseconds since 1970 and 0 for one without end,
   * its {@code reason}, and the {@code policies} a password was checked by. The {@code reason} of a
   * refused passkey is for the log of the server only.
   */
  public Map<String, Object> details() {
    return details == null ? Map.of() : details;
  }

  /**
   * What a client is told, for an endpoint where an administrator or the user themselves changes an
   * account. The {@code field} is that of the form.
   *
   * <p>Not for signing in or recovering an account: whether there is none, or it is locked, would tell
   * anyone who has one.
   */
  public RequestException answer() {
    int status =
        switch (type) {
          case NOT_FOUND, PASSKEY_NOT_FOUND -> 404;
          case ALREADY_EXISTS,
                  USERNAME_TAKEN,
                  PASSKEY_ALREADY_ADDED,
                  PASSKEY_LIMIT_REACHED,
                  LAST_SIGN_IN_METHOD,
                  BUSY ->
              409;
          case INACTIVE, LOCKED -> 403;
          case POLICY_VIOLATION -> 422;
          default -> 400;
        };
    String reason =
        switch (status) {
          case 404 -> "Not Found";
          case 409 -> "Conflict";
          case 403 -> "Forbidden";
          case 422 -> "Unprocessable Entity";
          default -> "Bad Request";
        };
    Map<String, Object> more = new LinkedHashMap<>();
    if (type == Type.POLICY_VIOLATION) {
      more.put("params", Map.of("policies", details().get("policies")));
    }
    String field =
        switch (type) {
          case USERNAME_TAKEN -> "username";
          case INVALID_CREDENTIALS -> "currentPassword";
          case POLICY_VIOLATION, PASSWORD_IN_HISTORY -> "newPassword";
          default -> null;
        };
    if (field != null) {
      more.put("field", field);
    }
    return type == Type.POLICY_VIOLATION
        ? RequestException.refusedField(status, reason, field, getMessage(), code(), more, this::text)
        : RequestException.refused(status, reason, getMessage(), code(), more);
  }
}
