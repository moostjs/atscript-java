package dev.atscript.astest;

import dev.atscript.db.QueryKind;
import dev.atscript.db.ReadRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;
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

  /** {@code rules}, and what {@code controls} says of the controls of a request. */
  static ReadRules of(
      ReadRules rules, BiFunction<QueryKind, Map<String, Object>, String> controls) {
    return new ReadRules() {
      @Override
      public boolean visible(String path) {
        return rules.visible(path);
      }

      @Override
      public Map<String, Object> scope() {
        return rules.scope();
      }

      @Override
      public String controls(QueryKind kind, Map<String, Object> given) {
        return controls.apply(kind, given);
      }
    };
  }

  /** What the tests call it. */
  static String name(QueryKind kind) {
    return kind == QueryKind.ONE ? "getOne" : kind.name().toLowerCase(Locale.ROOT);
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
