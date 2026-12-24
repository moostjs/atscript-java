package dev.atscript.auth;

import java.util.Map;

/**
 * Who a request comes from.
 *
 * @param sessionId the same for all tokens of a session
 * @param tokenId stands for the access token: it can be logged, and nobody can sign in with it
 * @param kind {@code session} for someone who signed in, or what {@link Sessions.Grant#kind} said
 * @param expiresAt when the access token is over, in milliseconds since 1970
 * @param data the fields of the app
 */
public record Session(
    String userId, String sessionId, String tokenId, String kind, long expiresAt, Map<String, Object> data) {}
