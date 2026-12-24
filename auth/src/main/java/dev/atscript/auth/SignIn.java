package dev.atscript.auth;

import dev.atscript.AtModel;

/**
 * A right password.
 *
 * @param factorDue whether a second factor has to follow
 * @param first whether the user has never signed in before
 */
public record SignIn<T extends AtModel>(User<T> user, boolean factorDue, boolean first) {}
