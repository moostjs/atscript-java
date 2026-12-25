package dev.atscript.auth;

import java.util.Map;

/**
 * A request for a passkey.
 *
 * @param options for the browser, as JSON: {@code PublicKeyCredential.parseCreationOptionsFromJSON} or
 *     {@code parseRequestOptionsFromJSON} reads them
 * @param challenge stays on the server, for the answer
 */
public record PasskeyRequest(Map<String, Object> options, PasskeyChallenge challenge) {}
