package dev.atscript.db;

import dev.atscript.db.Sorting.Key;
import dev.atscript.db.TextSearch.Search;
import java.util.List;
import java.util.Map;

/**
 * Reads the rows of an owner only. Every question of a table with an owner goes through here, so that
 * no condition can forget it.
 */
final class OwnedRows extends RowSource {
  private final RowSource rows;

  OwnedRows(RowSource rows) {
    super(rows.table, rows.database, rows.owner);
    this.rows = rows;
  }

  private Condition own(Condition where) {
    Map<String, Object> held = RowOwner.held(table, owner);
    return held.isEmpty() ? where : rows.where(held, ReadRules.ALL, null).and(where);
  }

  @Override
  Condition where(Map<String, Object> filter, ReadRules rules, Map<String, Object> scope) {
    return rows.where(filter, rules, scope);
  }

  @Override
  Condition found(Search search, Condition where) {
    return rows.found(search, where);
  }

  @Override
  Condition matching(List<AtColumn> columns, List<List<Object>> keys) {
    return rows.matching(columns, keys);
  }

  @Override
  long count(Condition where) {
    return rows.count(own(where));
  }

  @Override
  long count(Condition where, Ranking near, long reach) {
    return rows.count(own(where), near, reach);
  }

  @Override
  Found find(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, List<Key> order, Long limit,
      Long skip) {
    return rows.find(shown, keys, own(where), order, limit, skip);
  }

  @Override
  Found find(List<AtColumn> shown, List<AtColumn> keys, Page page, Long limit, Long skip) {
    return rows.find(
        shown,
        keys,
        new Page(page.search(), own(page.where()), page.order(), page.best(), page.excerpt()),
        limit,
        skip);
  }

  @Override
  Found near(
      List<AtColumn> shown, List<AtColumn> keys, Condition where, Ranking near, List<Key> order,
      long limit, Long skip) {
    return rows.near(shown, keys, own(where), near, order, limit, skip);
  }

  @Override
  Found findOfEach(
      List<AtColumn> by, List<AtColumn> shown, List<AtColumn> keys, Condition where,
      List<Key> order, Long limit, Long skip) {
    return rows.findOfEach(by, shown, keys, own(where), order, limit, skip);
  }

  @Override
  void checkZone(String zone) {
    rows.checkZone(zone);
  }

  @Override
  List<Map<String, Object>> totals(
      Condition where, TotalsLevel level, TotalsLevel outer, boolean count) {
    return rows.totals(own(where), level, outer, count);
  }
}
