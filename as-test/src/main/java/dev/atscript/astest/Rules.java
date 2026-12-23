package dev.atscript.astest;

import dev.atscript.db.ReadRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Rules from headers: what is hidden, and which rows are there. */
final class Rules {
  private Rules() {}

  /** {@code x-hide} names hidden fields; {@code scopes} are conditions, null for none. */
  @SafeVarargs
  static ReadRules of(Map<String, Object>... scopes) {
    return of(path -> !Request.names("x-hide", path), scopes);
  }

  @SafeVarargs
  static ReadRules of(Predicate<String> visible, Map<String, Object>... scopes) {
    List<Object> all = new ArrayList<>();
    for (Map<String, Object> scope : scopes) {
      if (scope != null) {
        all.add(scope);
      }
    }
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return visible.test(path);
      }

      @Override
      public Map<String, Object> scope() {
        return all.isEmpty() ? null : Map.of("$and", all);
      }
    };
  }

  /** A field, and all inside it. */
  static Predicate<String> without(String... names) {
    return path ->
        List.of(names).stream().noneMatch(one -> path.equals(one) || path.startsWith(one + "."));
  }

  /** {@code {field: <the value of the header>}}, or null without the header. */
  static Map<String, Object> scope(String field, String header) {
    String value = Request.header(header);
    return value == null ? null : Map.of(field, value);
  }
}
