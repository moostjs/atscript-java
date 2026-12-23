package dev.atscript.arbac;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.atscript.AtJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Against what {@code @aooth/arbac} answered: conformance/arbac.ts. */
class ArbacTest {
  private static final Map<String, Object> GOLDEN = golden();

  @SuppressWarnings("unchecked")
  private static Map<String, Object> golden() {
    try {
      return (Map<String, Object>)
          AtJson.parse(Files.readString(Path.of("../conformance/golden/arbac.json")));
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> maps(Object value) {
    return (List<Map<String, Object>>) value;
  }

  @SuppressWarnings("unchecked")
  private static List<String> names(Object value) {
    return value == null ? List.of() : (List<String>) value;
  }

  private static String[] array(Object value) {
    return names(value).toArray(String[]::new);
  }

  private static List<String> children(String path) {
    return names(map(GOLDEN.get("children")).get(path));
  }

  private static Scope scope(Map<String, Object> given) {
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
        out = out.related(one.getKey(), scope(map(one.getValue())));
      }
    }
    return out;
  }

  private static Grant grant(Object scopes) {
    return new Grant(maps(scopes).stream().map(ArbacTest::scope).toList());
  }

  /** As the generator writes them. */
  private static Map<String, Object> facts(Grant grant) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("filter", grant.filter());
    out.put("check", grant.check());
    Map<String, Object> projection = new LinkedHashMap<>();
    grant
        .projection()
        .paths
        .forEach(
            path -> projection.put(path, grant.projection().mode == Projection.Mode.ONLY ? 1 : 0));
    out.put("projection", projection);
    out.put(
        "shown", names(GOLDEN.get("paths")).stream().filter(grant.projection()::allows).toList());
    Map<String, Object> controls = new LinkedHashMap<>();
    grant
        .controls()
        .gates()
        .forEach(
            (name, gate) ->
                controls.put("$" + name, gate.closed() ? false : List.copyOf(gate.names())));
    out.put("controls", controls);
    out.put("writes", grant.writes() == null ? null : List.copyOf(new TreeSet<>(grant.writes())));
    out.put("set", grant.set());
    out.put("nested", List.copyOf(new TreeSet<>(grant.nestedWrites())));
    // (names no table: every name stands for itself)
    TreeSet<String> refs = new TreeSet<>(grant.refs(name -> name, new TreeSet<>(List.of("i", "j", "?"))));
    out.put("refs", refs.contains("?") ? true : List.copyOf(refs));
    out.put("inherits", grant.inherits());
    Map<String, Object> with = new LinkedHashMap<>();
    grant.relations().forEach(name -> with.put(name, facts(grant.related(name))));
    out.put("with", with);
    return out;
  }

  /** Numbers and the order of names do not matter. */
  private static Object plain(Object value) {
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new java.util.TreeMap<>();
      map.forEach(
          (key, one) ->
              out.put(
                  (String) key,
                  key.equals("writes") && one != null
                      ? List.copyOf(new TreeSet<>(names(one)))
                      : plain(one)));
      return out;
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>();
      list.forEach(one -> out.add(plain(one)));
      return out;
    }
    return value instanceof Number number ? (Object) number.doubleValue() : value;
  }

  private static void same(Object expected, Object actual, Object of) {
    assertEquals(plain(expected), plain(actual), () -> AtJson.write(of));
  }

  @Test
  void scopesAddUpAndNarrow() {
    for (Map<String, Object> one : maps(GOLDEN.get("scopes"))) {
      same(one.get("either"), facts(grant(one.get("a"))), one);
      same(one.get("both"), facts(grant(one.get("a")).and(grant(one.get("b")), ArbacTest::children)), one);
    }
  }

  private static Arbac<String> arbac(List<Map<String, Object>> given) {
    List<Role<String>> roles = new ArrayList<>();
    for (Map<String, Object> one : given) {
      Role<String> role = Role.named((String) one.get("id"));
      for (Map<String, Object> rule : maps(one.get("rules"))) {
        String resource = (String) rule.get("resource");
        String action = (String) rule.get("action");
        Object id = rule.get("id");
        Object from = rule.get("from");
        role =
            rule.get("effect") != null
                ? role.deny(resource, action)
                : id == null
                    ? role.allow(resource, action)
                    : role.allow(
                        resource,
                        action,
                        group ->
                            from != null && !from.equals(group)
                                ? null
                                : Scope.where(Map.of("$and", List.of(Map.of("id", id)))));
      }
      roles.add(role);
    }
    return new Arbac<>(roles);
  }

  /** The conditions of scopes that are told apart by an {@code id}. */
  private static Object ids(Object scopes) {
    List<Map<String, Object>> all = new ArrayList<>();
    for (Map<String, Object> scope : maps(scopes)) {
      if (scope.isEmpty()) {
        return null;
      }
      all.add(Map.of("$and", List.of(Map.of("id", scope.get("id")))));
    }
    return Conditions.either(all);
  }

  @Test
  void rolesAllowAndDeny() {
    int allowed = 0;
    for (Map<String, Object> one : maps(GOLDEN.get("roles"))) {
      Arbac<String> arbac = arbac(maps(one.get("roles")));
      for (Map<String, Object> asked : maps(one.get("asked"))) {
        Map<String, Object> user = map(asked.get("user"));
        String group = (String) map(user.get("attrs")).get("group");
        Subject<String> subject = new Subject<>("u", names(user.get("roles")), () -> group);
        if (asked.get("attenuate") != null) {
          Map<String, Object> less = map(asked.get("attenuate"));
          subject =
              subject.narrowed(
                  new Subject.Narrowing<>(
                      less.get("roles") == null ? null : names(less.get("roles")),
                      less.get("attrs") == null
                          ? null
                          : was -> (String) map(less.get("attrs")).get("group"),
                      Boolean.TRUE.equals(less.get("allowUnheldRoles"))));
        }
        Grant grant =
            arbac.evaluate((String) asked.get("resource"), (String) asked.get("action"), subject);
        assertEquals(asked.get("scopes") == null, grant == null, () -> AtJson.write(asked));
        if (grant != null) {
          allowed++;
          Object filter = ids(asked.get("scopes"));
          if (asked.get("narrowed") != null) {
            filter = Conditions.both(map(filter), map(ids(asked.get("narrowed"))));
          }
          same(filter, grant.filter(), asked);
        }
      }
    }
    assertEquals(true, allowed > 300, "Only " + allowed + " were allowed");
  }

  private static java.util.function.Function<String, Scope> scoping(Object given) {
    return user -> given == null ? null : scope(map(given));
  }

  @Test
  void accessToTables() {
    for (Map<String, Object> one : maps(GOLDEN.get("access"))) {
      Map<String, Object> given = map(one.get("given"));
      Access<String> access = Access.to("t");
      if (given.containsKey("scope")) {
        access = access.scope(scoping(given.get("scope")));
      }
      if (given.get("read") != null) {
        Map<String, Object> read = map(given.get("read"));
        access = read.containsKey("scope") ? access.read(scoping(read.get("scope"))) : access.read();
      }
      if (given.get("write") != null) {
        Map<String, Object> write = map(given.get("write"));
        Access.Op[] ops =
            names(write.get("ops")).stream()
                .map(op -> Access.Op.valueOf(op.toUpperCase(java.util.Locale.ROOT)))
                .toArray(Access.Op[]::new);
        // (without a name all are meant, here none)
        if (ops.length > 0) {
          access =
              write.containsKey("scope")
                  ? access.write(scoping(write.get("scope")), ops)
                  : access.write(ops);
        }
      }
      if (given.get("actions") != null) {
        Map<String, Object> actions = map(given.get("actions"));
        access =
            actions.containsKey("scope")
                ? access.actions(scoping(actions.get("scope")), array(actions.get("names")))
                : access.actions(array(actions.get("names")));
      }
      List<Object> rules = new ArrayList<>();
      for (Rule<String> rule : access.rules()) {
        Scope scope = rule.scope().of("", "u");
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("action", rule.action());
        out.put("scope", scope == null ? null : facts(new Grant(List.of(scope))));
        rules.add(out);
      }
      same(one.get("rules"), rules, given);
    }
  }

  @Test
  void asksAboutTheUserOnceAndOnlyIfItMatters() {
    AtomicInteger asked = new AtomicInteger();
    Subject<String> subject =
        new Subject<>(
            "u",
            List.of("r"),
            () -> {
              asked.incrementAndGet();
              return "x";
            });
    Arbac<String> arbac =
        Arbac.of(
            Role.<String>named("r")
                .allow("a", "read")
                .allow("a", "write", user -> Scope.where(Map.of("by", user)))
                .allow("a", "write", user -> null));
    arbac.evaluate("a", "read", subject);
    assertEquals(0, asked.get());
    assertEquals(Map.of("by", "x"), arbac.evaluate("a", "write", subject).filter());
    assertEquals(1, asked.get());
    assertNull(arbac.evaluate("a", "other", subject));
  }

  @Test
  void refusesWhatCannotBeMeant() {
    assertThrows(IllegalArgumentException.class, () -> Arbac.of(Role.named("a"), Role.named("a")));
    assertThrows(IllegalStateException.class, () -> Scope.ALL.only("a").without("b"));
    assertThrows(IllegalArgumentException.class, () -> Scope.ALL.only());
    assertThrows(IllegalArgumentException.class, () -> new Grant(List.of()));
  }
}
