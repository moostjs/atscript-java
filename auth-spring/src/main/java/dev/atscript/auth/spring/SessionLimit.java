package dev.atscript.auth.spring;

/**
 * In how many places a user may be signed in.
 *
 * @param refuses whether another sign-in is refused at the limit; else the user is asked to end the other
 *     sessions
 */
public record SessionLimit(int most, boolean refuses) {}
