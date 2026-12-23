package dev.atscript.arbac;

import java.util.List;
import java.util.Map;

/** Reads the scopes of a recording. */
public final class Scopes {
  private Scopes() {}

  public static Scope of(Map<String, Object> given) {
    Scope out = Scope.ALL;
    if (given.get("filter") != null) {
      out = Scope.where(map(given.get("filter")));
    }
    if (given.get("check") != null) {
      out = out.check(map(given.get("check")));
    }
    if (given.get("projection") != null) {
      Map<String, Object> projection = map(given.get("projection"));
      String[] paths = projection.keySet().toArray(String[]::new);
      out =
          ((Number) projection.values().iterator().next()).intValue() == 1
              ? out.only(paths)
              : out.without(paths);
    }
    if (given.get("allowedFields") != null) {
      out = out.writes(array(given.get("allowedFields")));
    }
    if (given.get("set") != null) {
      for (Map.Entry<String, Object> one : map(given.get("set")).entrySet()) {
        out = out.set(one.getKey(), one.getValue());
      }
    }
    if (given.get("controls") != null) {
      for (Map.Entry<String, Object> one : map(given.get("controls")).entrySet()) {
        out =
            one.getValue() instanceof List<?> names
                ? one.getKey().equals("$with") ? out.loads(array(names)) : out.groupsBy(array(names))
                : out.refuse(one.getKey());
      }
    }
    if (given.get("nestedWrites") != null) {
      out = out.nestedWrites(array(given.get("nestedWrites")));
    }
    if (given.get("checkRefs") != null) {
      out =
          given.get("checkRefs") instanceof List<?> names
              ? out.checkRefs(array(names))
              : out.checkRefs();
    }
    if (given.get("with") != null) {
      for (Map.Entry<String, Object> one : map(given.get("with")).entrySet()) {
        out = out.related(one.getKey(), of(map(one.getValue())));
      }
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  private static String[] array(Object value) {
    return ((List<?>) value).toArray(String[]::new);
  }
}
