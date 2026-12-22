package dev.atscript.query;

import java.util.Objects;

/**
 * A regular expression given as a filter value in code. (A URL holds a pattern as its text, {@code
 * "/^Jo/i"}.) The source is JavaScript's dialect.
 */
public record RegExpValue(String source, String flags) {
  public RegExpValue {
    Objects.requireNonNull(source);
    Objects.requireNonNull(flags);
  }

  @Override
  public String toString() {
    return "/" + source + "/" + flags;
  }
}
