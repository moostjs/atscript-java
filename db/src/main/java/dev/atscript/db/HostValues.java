package dev.atscript.db;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Computes the fields a view declares with {@code @db.compute.host}: the database has none of them. */
@FunctionalInterface
public interface HostValues {
  /**
   * Puts the values of {@code fields} into the rows of one response. The rows hold what the model
   * says the fields are computed from, whether or not the client asked for it.
   */
  void fill(List<Map<String, Object>> rows, Set<String> fields);
}
