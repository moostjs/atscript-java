package dev.atscript.db;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * The actions of a table, for a view that shows its rows and offers them there too.
 *
 * @param table the actions of the table
 * @param path where the table is served
 * @param actions the names of those to offer; none for all that are for rows
 * @param ids the fields of a key of the table, each with the field of the view that holds it; none
 *     where the view shows the fields clients address the rows of the table by, each once
 * @param access what the current request may do there: null when the table refuses it
 */
public record ActionSource(
    TableActions table,
    String path,
    List<String> actions,
    Map<String, String> ids,
    Supplier<Access> access) {
  /** The rules of the table. */
  public record Access(ReadRules reads, ActionRules actions) {}

  /** Runs an action by its own endpoint, so that everything is checked that is checked there. */
  @FunctionalInterface
  public interface Runner {
    /** {@code path} is that of the endpoint, {@code body} what a client would post. */
    Batch run(String path, Map<String, Object> body);
  }

  /**
   * What came of some rows.
   *
   * @param ran whether the handler was called, so that rows may have changed
   * @param summary as {@link ActionRun#summary} tells it, or null when something else answered
   * @param message the {@code message} the handler answered with, or null
   * @param failure when it failed: {@code reason}, {@code status} and perhaps a {@code code}; or null
   */
  public record Batch(
      boolean ran, Map<String, Object> summary, String message, Map<String, Object> failure) {}
}
