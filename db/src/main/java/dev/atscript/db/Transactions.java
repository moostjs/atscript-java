package dev.atscript.db;

import java.util.function.Supplier;

/** Runs work in a transaction of the application's own transaction manager. */
@FunctionalInterface
public interface Transactions {
  /** The result of {@code work}; what it throws takes everything back. */
  <T> T run(Supplier<T> work);
}
