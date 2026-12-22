package dev.atscript.db;

/**
 * Turns a text into the list of numbers that stands for its meaning, as the model does that made those
 * in the fields marked {@code @db.search.vector}. A client that searches with {@code $vector} gets the
 * rows whose numbers are nearest.
 */
@FunctionalInterface
public interface Embedding {
  /**
   * @param index the vector index the request names, or null for the first one of the table
   */
  double[] of(String text, AtTable table, String index);
}
