package dev.atscript.db;

/** Whether rows are found by what they mean: that takes an {@link Embedding}, and the database. */
public enum Meanings {
  /** The application has no embedding. */
  NONE,
  /** It has one, but the database cannot compare vectors. */
  UNCOMPARED,
  COMPARED
}
