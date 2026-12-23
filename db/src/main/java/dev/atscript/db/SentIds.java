package dev.atscript.db;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * The ids a client sent for an action, where its rows have others now: answers name rows by those,
 * and count each of them, also several of one row.
 */
final class SentIds {
  /** The rows have the ids that were sent. */
  static final SentIds SAME = new SentIds(List.of(), List.of());

  private final List<Map<String, Object>> sent;

  /** For each id sent the {@link RowIds#text} of the one its row has. */
  private final List<String> rows;

  private SentIds(List<Map<String, Object>> sent, List<String> rows) {
    this.sent = sent;
    this.rows = rows;
  }

  static SentIds of(List<Map<String, Object>> sent, List<Map<String, Object>> now) {
    List<String> rows = now.stream().map(RowIds::text).toList();
    return Set.copyOf(rows).size() == rows.size()
            && rows.equals(sent.stream().map(RowIds::text).toList())
        ? SAME
        : new SentIds(sent, rows);
  }

  /** Each id once. */
  static List<Map<String, Object>> distinct(List<Map<String, Object>> ids) {
    Map<String, Map<String, Object>> out = new LinkedHashMap<>();
    ids.forEach(id -> out.putIfAbsent(RowIds.text(id), id));
    return List.copyOf(out.values());
  }

  /** How many ids were sent for these rows. */
  int count(List<Map<String, Object>> ids) {
    if (this == SAME) {
      return ids.size();
    }
    Set<String> some = new HashSet<>();
    ids.forEach(id -> some.add(RowIds.text(id)));
    return (int) rows.stream().filter(some::contains).count();
  }

  /**
   * What is told of some rows, once for each id sent and in the order of those. {@code id} gives the
   * id of the row an entry is about, {@code by} the entry with another one.
   */
  <T> List<T> told(
      List<T> entries,
      Function<T, Map<String, Object>> id,
      BiFunction<T, Map<String, Object>, T> by) {
    if (this == SAME) {
      return entries;
    }
    Map<String, T> byRow = new HashMap<>();
    entries.forEach(entry -> byRow.putIfAbsent(RowIds.text(id.apply(entry)), entry));
    List<T> out = new ArrayList<>();
    for (int i = 0; i < sent.size(); i++) {
      T entry = byRow.get(rows.get(i));
      if (entry != null) {
        out.add(by.apply(entry, sent.get(i)));
      }
    }
    return out;
  }

  /** The first id sent for a row. */
  Map<String, Object> of(Map<String, Object> id) {
    return this == SAME ? id : sent.get(rows.indexOf(RowIds.text(id)));
  }

  /** {@link #told(List, Function, BiFunction)} for the entries of a summary. */
  List<Map<String, Object>> told(List<Map<String, Object>> entries) {
    return told(
        entries,
        entry -> Values.object(entry.get("id")),
        (entry, id) -> {
          Map<String, Object> out = new LinkedHashMap<>(entry);
          out.put("id", id);
          return out;
        });
  }
}
