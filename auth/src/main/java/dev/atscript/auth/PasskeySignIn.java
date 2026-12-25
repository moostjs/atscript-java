package dev.atscript.auth;

import dev.atscript.AtModel;

/**
 * A right passkey. No second factor has to follow: the device has asked for a fingerprint, a face or a PIN,
 * always.
 *
 * @param first whether the user has never signed in before
 * @param passkey the one that was used
 * @param counterWentBack whether the counter of the device did not go up. The passkey may have been copied;
 *     it is no proof, as sign-ins at the same time do it too
 */
public record PasskeySignIn<T extends AtModel>(
    User<T> user, boolean first, Passkey passkey, boolean counterWentBack) {}
