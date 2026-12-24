package dev.atscript;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Whether two JSON Schemas say the same, whatever they name the types they refer to, and whether a
 * type is referred to or written out.
 */
final class SameSchema {
  private final Map<?, ?> theirs;
  private final Map<?, ?> ours;
  private final Set<String> met = new HashSet<>();
  private final String difference;

  SameSchema(Map<?, ?> theirs, Map<?, ?> ours) {
    this.theirs = theirs;
    this.ours = ours;
    this.difference = compare(theirs, ours, "");
  }

  /** Where they differ and how, or null. */
  String difference() {
    return difference;
  }

  private String compare(Object a, Object b, String at) {
    if (a instanceof Map<?, ?> && b instanceof Map<?, ?>) {
      // (types may refer to themselves)
      if (!met.add(AtJson.write(a) + "\n" + AtJson.write(b))) {
        return null;
      }
      Map<String, Object> left = resolved(a, theirs);
      Map<String, Object> right = resolved(b, ours);
      Set<String> names = new TreeSet<>(left.keySet());
      names.addAll(right.keySet());
      for (String name : names) {
        String here = at + "/" + name;
        // (branches without a name have an address at the root of a schema only: Java has all types in
        // one, and says nothing of them)
        if (name.equals("mapping")
            && !right.containsKey(name)
            && ((Map<?, ?>) left.get(name))
                .values().stream().allMatch(to -> to.toString().startsWith("#/oneOf/"))) {
          continue;
        }
        if (!left.containsKey(name) || !right.containsKey(name)) {
          return here + " only in " + (left.containsKey(name) ? "TypeScript" : "Java");
        }
        // (the branches it leads to are compared where they are; here only for which values)
        String found =
            name.equals("mapping")
                ? ((Map<?, ?>) left.get(name)).keySet().equals(((Map<?, ?>) right.get(name)).keySet())
                    ? null
                    : here + " other values"
                : compare(left.get(name), right.get(name), here);
        if (found != null) {
          return found;
        }
      }
      return null;
    }
    if (a instanceof List<?> left && b instanceof List<?> right && left.size() == right.size()) {
      for (int i = 0; i < left.size(); i++) {
        String found = compare(left.get(i), right.get(i), at + "/" + i);
        if (found != null) {
          return found;
        }
      }
      return null;
    }
    return java.util.Objects.equals(a, b) ? null : at + ": " + a + " and " + b;
  }

  /** The schema a reference leads to, with what stands beside the reference. */
  private static Map<String, Object> resolved(Object schema, Map<?, ?> root) {
    Map<String, Object> out = target(schema, root);
    // (null beside a type that is referred to, or in the type that is written out)
    if (out.get("anyOf") instanceof List<?> either
        && either.size() == 2
        && Map.of("type", "null").equals(either.get(1))) {
      Map<String, Object> one = target(either.get(0), root);
      if (one.get("type") instanceof String type && !one.containsKey("const") && !one.containsKey("enum")) {
        out.remove("anyOf");
        one.put("type", List.of(type, "null"));
        one.putAll(out);
        return one;
      }
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> target(Object schema, Map<?, ?> root) {
    Map<String, Object> out = new LinkedHashMap<>((Map<String, Object>) schema);
    out.remove("$defs");
    while (true) {
      Object ref = out.remove("$ref");
      if (ref == null
          && out.get("allOf") instanceof List<?> one
          && one.size() == 1
          && one.get(0) instanceof Map<?, ?> only
          && only.size() == 1
          && only.containsKey("$ref")) {
        ref = only.get("$ref");
        out.remove("allOf");
      }
      if (ref == null) {
        return out;
      }
      String name = ((String) ref).substring("#/$defs/".length());
      Map<String, Object> target =
          new LinkedHashMap<>((Map<String, Object>) ((Map<?, ?>) root.get("$defs")).get(name));
      target.putAll(out);
      out = target;
    }
  }
}
