package dev.atscript.query;

/** A query text that cannot be read. The message is the one the TypeScript parser gives. */
public final class QuerySyntaxException extends IllegalArgumentException {
  public QuerySyntaxException(String message) {
    super(message);
  }
}
