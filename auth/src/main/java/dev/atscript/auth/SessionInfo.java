package dev.atscript.auth;

import java.util.Map;

/**
 * A session for a list of them. The times are in milliseconds since 1970.
 *
 * @param expiresAt when it is over if it is not used
 * @param lastSeenAt 0 where that is not noted
 * @param metadata as {@code ip}, {@code userAgent} and {@code label}
 */
public record SessionInfo(
    String sessionId,
    String userId,
    String kind,
    long createdAt,
    long expiresAt,
    long lastSeenAt,
    Map<String, Object> metadata) {}
