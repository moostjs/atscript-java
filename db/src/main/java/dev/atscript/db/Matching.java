package dev.atscript.db;

import java.util.List;
import java.util.Map;

/**
 * What the application wants of the rows a query of a client finds:
 *
 * <pre>{@code
 * Matching.DEFAULT.select("title").within(Map.of("closed", false)).atMost(200)
 * }</pre>
 */
public final class Matching {
  /** The keys of 1000 rows at most. */
  public static final Matching DEFAULT = new Matching(List.of(), Map.of(), 1000);

  final List<String> select;
  final Map<String, Object> within;
  final int most;

  private Matching(List<String> select, Map<String, Object> within, int most) {
    this.select = select;
    this.within = within;
    this.most = most;
  }

  /**
   * Fields to read beside the key. The request must be allowed to see them; what is write-only in an
   * object is left out.
   */
  public Matching select(String... fields) {
    return new Matching(List.of(fields), within, most);
  }

  /**
   * A condition rows have to meet as well. It is the application's own and may name any field: never
   * take the names in it from a client.
   */
  public Matching within(Map<String, Object> condition) {
    return new Matching(select, condition, most);
  }

  /** More rows are refused. A client may ask for a lower limit, not for a higher one. */
  public Matching atMost(int rows) {
    if (rows < 1) {
      throw new IllegalArgumentException("A limit is 1 or more, got " + rows);
    }
    return new Matching(select, within, rows);
  }
}
