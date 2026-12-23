package dev.atscript.spring;

import dev.atscript.query.FilterVisitor;
import dev.atscript.query.Filters;
import dev.atscript.query.QuerySyntaxException;
import dev.atscript.query.QueryUrl;
import java.util.List;
import java.util.Map;

/** Which app and table a query for presets is about: it has to say so for every row it can find. */
record PresetScope(boolean app, boolean tableKey, boolean preferences) {
  private static final PresetScope NONE = new PresetScope(false, false, false);

  /** (what is said in an "or" or a "not" does not hold for every row) */
  private static final FilterVisitor<PresetScope> VISITOR =
      new FilterVisitor<>() {
        @Override
        public PresetScope comparison(String field, String op, Object value) {
          return op.equals("$eq") && value instanceof String text
              ? new PresetScope(
                  field.equals("app") && !text.isEmpty(),
                  field.equals("tableKey") && !text.isEmpty(),
                  field.equals("type") && text.equals("appConf"))
              : NONE;
        }

        @Override
        public PresetScope and(List<PresetScope> children) {
          return new PresetScope(
              children.stream().anyMatch(PresetScope::app),
              children.stream().anyMatch(PresetScope::tableKey),
              children.stream().anyMatch(PresetScope::preferences));
        }

        @Override
        public PresetScope or(List<PresetScope> children) {
          return NONE;
        }

        @Override
        public PresetScope not(PresetScope child) {
          return NONE;
        }

        @Override
        public PresetScope relation(String field, String op, Map<String, Object> operand) {
          return NONE;
        }
      };

  /** Refuses a query for rows of any app, or of any table but for the preferences for the app. */
  static void check(String query) {
    Map<?, ?> filter;
    try {
      filter = (Map<?, ?>) QueryUrl.parseUrl(query == null ? "" : query).get("filter");
    } catch (QuerySyntaxException e) {
      // (the query itself is refused for that)
      return;
    }
    @SuppressWarnings("unchecked")
    PresetScope said = Filters.walkFilter((Map<String, ?>) filter, VISITOR);
    if (!said.app) {
      throw PresetWrites.wrong("Preset reads must include 'app'", "missing_scope");
    }
    if (!said.tableKey && !said.preferences) {
      throw PresetWrites.wrong(
          "Preset / userConf reads must include 'tableKey'", "missing_scope");
    }
  }
}
