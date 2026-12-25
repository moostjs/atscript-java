package dev.atscript.db;

import java.util.function.Supplier;

/** Runs work in a transaction of the application's own transaction manager. */
@FunctionalInterface
public interface Transactions {
  /** The result of {@code work}; what it throws takes everything back. */
  <T> T run(Supplier<T> work);

  /** Whether the caller is in a transaction already. */
  default boolean active() {
    return false;
  }

  /**
   * The database has taken back the transaction the caller is in, as after a deadlock, and would go on
   * with a new one: the transaction has to end with this error, also when the application catches it.
   */
  default void over(RuntimeException error) {}

  /** Runs {@code check} before the transaction the caller is in is stored; what it throws takes it back. */
  default void beforeCommit(Runnable check) {}

  /** The error the transaction the caller is in was taken back with, or null. */
  default RuntimeException over() {
    return null;
  }
}
