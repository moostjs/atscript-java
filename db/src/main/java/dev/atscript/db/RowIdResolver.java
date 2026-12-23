package dev.atscript.db;

import java.util.List;

/**
 * Tells the ids rows have now by those clients send, where an id can change: a code that was renamed
 * and still is in links.
 *
 * <p>It is asked once for each request that names rows by ids, with all of them, before a row is
 * read. An id is the text of a path, or a map of the fields of a key; for an action always a map.
 *
 * <p>It returns one id for each, in the same order. An id that names a row, and one it knows nothing
 * of, are returned as they are. Look for rows {@linkplain RowIdUse#within within the scope} of the
 * request: one it does not see must not stand in the way of one it does. The row is then read as if
 * the client had sent the id returned, by the same rules; where an answer names a row, it does so by
 * the id the client sent.
 */
@FunctionalInterface
public interface RowIdResolver {
  List<?> resolve(List<?> ids, RowIdUse use);
}
