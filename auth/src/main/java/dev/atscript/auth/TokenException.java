package dev.atscript.auth;

import java.util.Map;

/** Why a token cannot be used, or no new one is given. */
public final class TokenException extends RuntimeException {
  public enum Type {
    /** It is none, over, revoked, or of the wrong kind. */
    INVALID_TOKEN("Invalid token"),
    /** A refresh token was used again after its time: someone else may have a copy. The session is over. */
    REFRESH_REUSE_DETECTED("Refresh token reuse detected"),
    /** The user has as many sessions as they may. */
    MAX_CONCURRENT_REACHED("Maximum concurrent credentials reached for user");

    private final String message;

    Type(String message) {
      this.message = message;
    }
  }

  private final Type type;
  private final transient Map<String, Object> details;

  TokenException(Type type, Map<String, Object> details) {
    super(type.message);
    this.type = type;
    this.details = details;
  }

  public Type type() {
    return type;
  }

  /** {@code userId}, {@code sessionId}, {@code limit} … as far as they are known. Not for clients. */
  public Map<String, Object> details() {
    return details == null ? Map.of() : details;
  }
}
