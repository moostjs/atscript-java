package dev.atscript.db;

/**
 * Where in a request a write is.
 *
 * @param reads what the request may see at this place
 * @param depth how many rows it is inside of
 * @param now the time of the request
 */
record Level(ReadRules reads, int depth, long now) {
  private static final int MAX = 3;

  Level below(AtTable.Relation relation) {
    return new Level(reads.related(relation.name()), depth + 1, now);
  }

  /** For rows of the server's own making. */
  Level alone() {
    return new Level(ReadRules.ALL, MAX, now);
  }

  /** Whether rows may hold other rows here. */
  boolean nests() {
    return depth < MAX;
  }
}
