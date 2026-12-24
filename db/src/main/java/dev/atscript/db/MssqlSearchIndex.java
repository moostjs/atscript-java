package dev.atscript.db;

import java.util.Map;

/** A full-text index of SQL Server. */
final class MssqlSearchIndex extends SearchIndex {
  MssqlSearchIndex(Map<String, Object> raw, AtTable table) {
    super(raw, table);
  }

  // TODO: CONTAINSTABLE, as the TypeScript adapter does it once it has full-text search
  @Override
  Match match(String term, boolean ranked, String fuzzy) {
    throw RequestException.unavailable(
        "$search", "Text search is not supported on SQL Server yet", "SEARCH_NOT_SUPPORTED");
  }
}
