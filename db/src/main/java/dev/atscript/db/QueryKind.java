package dev.atscript.db;

/** What the controls are of that {@link ReadRules#controls} is asked about. */
public enum QueryKind {
  /** {@code GET /query}, and a query that names the rows of an action. */
  QUERY,
  /** {@code GET /pages}. */
  PAGES,
  /** {@code GET /one}. */
  ONE,
  /** {@code GET /geo}. */
  GEO,
  /** What {@code $with} says of a relation it loads. */
  RELATED,
  /** The inner level of totals of totals, {@code $from}; the outer one is a {@link #QUERY}. */
  NESTED
}
