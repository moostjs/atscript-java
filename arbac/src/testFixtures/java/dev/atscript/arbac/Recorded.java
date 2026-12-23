package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** The users and the roles of the cases of conformance/arbac-tables.ts. */
public final class Recorded {
  private Recorded() {}

  /** The roles of a case, with {@code prefix} before their names. */
  public static List<Role<Map<String, Object>>> roles(Map<String, Object> one, String prefix) {
    List<Role<Map<String, Object>>> out = new ArrayList<>();
    for (Object raw : (List<?>) one.get("roles")) {
      Map<String, Object> given = object(raw);
      Role<Map<String, Object>> role = Role.named(prefix + given.get("id"));
      for (Object rawRule : (List<?>) given.get("rules")) {
        Map<String, Object> rule = object(rawRule);
        String resource = (String) rule.get("resource");
        String action = (String) rule.get("action");
        Object group = rule.get("group");
        Scope scope = rule.get("scope") == null ? Scope.ALL : Scopes.of(object(rule.get("scope")));
        role =
            rule.get("effect") != null
                ? role.deny(resource, action)
                : role.allow(
                    resource,
                    action,
                    user -> group != null && !group.equals(user.get("group")) ? null : scope);
      }
      out.add(role);
    }
    return out;
  }

  public static Subject<Map<String, Object>> subject(Map<String, Object> one, String prefix) {
    Map<String, Object> user = object(one.get("user"));
    Subject<Map<String, Object>> out =
        new Subject<>("u", names(user.get("roles"), prefix), () -> object(user.get("attrs")));
    if (one.get("claims") == null) {
      return out;
    }
    Map<String, Object> claims = object(one.get("claims"));
    return out.narrowed(
        new Subject.Narrowing<>(
            claims.get("roles") == null ? null : names(claims.get("roles"), prefix),
            claims.get("attrs") == null
                ? null
                : was -> {
                  Map<String, Object> merged = new HashMap<>(was);
                  merged.putAll(object(claims.get("attrs")));
                  return merged;
                },
            Boolean.TRUE.equals(claims.get("allowUnheldRoles"))));
  }

  private static List<String> names(Object raw, String prefix) {
    return ((List<?>) raw).stream().map(name -> prefix + name).toList();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
