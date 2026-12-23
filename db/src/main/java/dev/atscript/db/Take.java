package dev.atscript.db;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Which rows of a filter to take, and in which order:
 *
 * <pre>{@code
 * Take.first(100)
 * Take.first(20).byDescending("createdAt").skip(40)
 * }</pre>
 *
 * <p>Rows that are equal in what they are ordered by, come in the order of the primary key.
 */
public final class Take {
  public static final Take ALL = new Take(Map.of(), null, null, List.of());

  /** 1 or -1 by field, as in {@code $sort}. */
  final Map<String, Object> sort;

  final Long limit;
  final Long skip;

  /** The relations to load, {@code a.b} for one inside another. */
  final List<String> with;

  private Take(Map<String, Object> sort, Long limit, Long skip, List<String> with) {
    this.sort = sort;
    this.limit = limit;
    this.skip = skip;
    this.with = with;
  }

  public static Take first(long limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("A limit is 1 or more, got " + limit);
    }
    return new Take(Map.of(), limit, null, List.of());
  }

  /** The smallest value of a field ({@code address.city}) first; then as asked next. */
  public Take by(String field) {
    return by(field, 1);
  }

  public Take byDescending(String field) {
    return by(field, -1);
  }

  private Take by(String field, int direction) {
    Map<String, Object> out = new LinkedHashMap<>(sort);
    out.put(field, direction);
    return new Take(Collections.unmodifiableMap(out), limit, skip, with);
  }

  /** Leaves out the first rows. Only for reading. */
  public Take skip(long skip) {
    if (skip < 0) {
      throw new IllegalArgumentException("Cannot skip " + skip + " rows");
    }
    return new Take(sort, limit, skip, with);
  }

  /**
   * Loads related rows too: {@code Take.ALL.with("team", "tasks.comments")}. Only for reading, and only
   * for models that name them ({@code team?: Team}).
   */
  public Take with(String... relations) {
    return new Take(
        sort, limit, skip, Stream.concat(with.stream(), Stream.of(relations)).distinct().toList());
  }
}
