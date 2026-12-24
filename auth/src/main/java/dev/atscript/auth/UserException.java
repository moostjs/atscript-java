package dev.atscript.auth;

import java.util.Map;

/** Why something cannot be done with a user. */
public final class UserException extends RuntimeException {
  /** The reasons, with the codes clients and translators know them by. */
  public enum Type {
    NOT_FOUND("NOT_FOUND", "Not found"),
    ALREADY_EXISTS("AOOTH_USER_ALREADY_EXISTS", "User already exists"),
    LOCKED("AOOTH_USER_LOCKED", "Account is locked"),
    INACTIVE("AOOTH_USER_INACTIVE", "Account is not active"),
    INVALID_CREDENTIALS("INVALID_CREDENTIALS", "Invalid credentials"),
    POLICY_VIOLATION("AOOTH_USER_POLICY_VIOLATION", "Password does not meet policy requirements"),
    PASSWORD_IN_HISTORY("PASSWORD_IN_HISTORY", "Password was recently used"),
    MFA_INVALID("MFA_INVALID", "Invalid MFA code"),
    MFA_NOT_CONFIGURED("MFA_NOT_CONFIGURED", "MFA method is not configured"),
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

  /**
   * More about it: {@code lockEnds} for a lock, in milliseconds since 1970 and 0 for one without end,
   * its {@code reason}, and the {@code policies} a password was checked by.
   */
  public Map<String, Object> details() {
    return details == null ? Map.of() : details;
  }
}
