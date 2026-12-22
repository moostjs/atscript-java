package dev.atscript;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes a type for clients: the payload {@code deserializeAnnotatedType} of the TypeScript runtime
 * reads, equal to the one its {@code serializeAnnotatedType} writes.
 */
public final class AtSerializer {
  private static final int VERSION = 2;

  /** The id given to a repeated type without one of its own. */
  private static final String ANONYMOUS = "Recursive";

  private record First(AtNode node, double refDepth) {}

  private final SerializeOptions options;
  private final Map<String, First> written = new HashMap<>();
  private final Map<String, String> firstKeys = new HashMap<>();
  private final Map<AtDef, String> ids = new IdentityHashMap<>();
  private final Set<String> takenIds = new HashSet<>();
  private final Set<AtDef> repeated = Collections.newSetFromMap(new IdentityHashMap<>());
  private final Map<AtDef, Integer> cuts = new IdentityHashMap<>();
  private final Map<AtDef, Integer> identities = new IdentityHashMap<>();

  private AtSerializer(SerializeOptions options) {
    this.options = options;
  }

  /** The payload of a type, as plain values. */
  public static Map<String, Object> serialize(AtNode type, SerializeOptions options) {
    AtSerializer serializer = new AtSerializer(options);
    serializer.index(type);
    Map<String, Object> out = serializer.node(type, options.refDepth);
    out.put("$v", VERSION);
    return out;
  }

  /** The payload of a type as JSON. */
  public static String toJson(AtNode type, SerializeOptions options) {
    return AtJson.write(serialize(type, options));
  }

  // Before writing: which types are met more than once

  private record Visit(AtNode node, double depth) {}

  private void index(AtNode root) {
    Set<AtDef> walked = Collections.newSetFromMap(new IdentityHashMap<>());
    Set<AtDef> counted = Collections.newSetFromMap(new IdentityHashMap<>());
    Map<Object, List<AtDef>> groups = new LinkedHashMap<>();
    Deque<Visit> pending = new ArrayDeque<>();
    pending.push(new Visit(root, options.refDepth));
    while (!pending.isEmpty()) {
      Visit visit = pending.pop();
      AtNode node = visit.node;
      AtDef def = node.def;
      boolean primitive = def.kind == AtDef.Kind.FINAL;
      boolean first = walked.add(def);
      if (!primitive) {
        if (counted.contains(def) && node.id == null) {
          repeated.add(def);
        }
        counted.add(def);
        if (first && node.id == null) {
          List<AtDef> group = groups.computeIfAbsent(node.cutKey(), key -> new ArrayList<>());
          group.add(def);
        }
      }
      List<Visit> next = new ArrayList<>();
      if (first) {
        for (AtNode prop : def.props) {
          next.add(new Visit(prop, visit.depth));
        }
        for (AtDef.PropPattern pattern : def.patterns) {
          next.add(new Visit(pattern.node, visit.depth));
        }
        if (def.of != null) {
          next.add(new Visit(def.of, visit.depth));
        }
        for (AtNode item : def.items) {
          next.add(new Visit(item, visit.depth));
        }
      }
      if ((first || primitive) && visit.depth >= 1 && node.refTarget != null) {
        next.add(new Visit(node.refTarget, visit.depth - 1));
      }
      for (int i = next.size() - 1; i >= 0; i--) {
        pending.push(next.get(i));
      }
    }
    int tag = 0;
    for (List<AtDef> group : groups.values()) {
      if (group.size() > 1) {
        for (AtDef def : group) {
          cuts.put(def, tag);
        }
        tag++;
      }
    }
  }

  /** The payload id of a named type: distinct types never share one. */
  private String idOf(AtNode node) {
    String known = ids.get(node.def);
    if (known == null) {
      String base = node.id != null ? node.id : ANONYMOUS;
      known = base;
      for (int n = 1; !takenIds.add(known); n++) {
        known = base + "@" + n;
      }
      ids.put(node.def, known);
    }
    return known;
  }

  // Writing

  private Map<String, Object> node(AtNode node, double refDepth) {
    String key = node.id != null || repeated.contains(node.def) ? idOf(node) : null;
    First first = key == null ? null : written.get(key);
    Map<String, Object> out = new LinkedHashMap<>();
    if (first != null) {
      boolean differs =
          (node.id != null && !node.id.equals(first.node.id))
              || !firstKeys
                  .computeIfAbsent(key, k -> fingerprint(first.node, first.refDepth))
                  .equals(fingerprint(node, refDepth));
      Map<String, Object> ref = differs ? ref(node, refDepth) : null;
      Map<String, Object> type = new LinkedHashMap<>();
      type.put("kind", "$ref");
      type.put("id", key);
      if (differs) {
        type.put("own", true);
      }
      out.put("type", type);
      out.put("metadata", differs ? metadata(node, 0, refDepth) : new LinkedHashMap<>());
      identity(node, key, out);
      if (ref != null) {
        out.put("ref", ref);
      }
      return out;
    }
    if (key != null) {
      written.put(key, new First(node, refDepth));
    }
    out.put("type", def(node.def, refDepth));
    out.put("metadata", metadata(node, 0, refDepth));
    identity(node, key, out);
    Integer cut = cuts.get(node.def);
    if (cut != null) {
      out.put("cut", cut);
    }
    Map<String, Object> ref = ref(node, refDepth);
    if (ref != null) {
      out.put("ref", ref);
    }
    return out;
  }

  private static void identity(AtNode node, String key, Map<String, Object> out) {
    if (node.optional) {
      out.put("optional", true);
    }
    if (key != null) {
      out.put("id", key);
      if (node.id == null) {
        out.put("anon", true);
      } else if (!key.equals(node.id)) {
        out.put("origId", node.id);
      }
    }
  }

  private Map<String, Object> ref(AtNode node, double refDepth) {
    if (refDepth <= 0 || node.refTarget == null) {
      return null;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("field", node.refField);
    out.put(
        "type",
        refDepth == 0.5
            ? shallow(node.refTarget, 1, true, refDepth)
            : node(node.refTarget, refDepth - 1));
    return out;
  }

  private Map<String, Object> def(AtDef def, double refDepth) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("kind", def.kind.wire);
    switch (def.kind) {
      case FINAL -> {
        out.put("designType", def.designType);
        out.put("tags", def.tags);
        if (def.literal != null && !def.phantom) {
          out.put("value", def.literal);
        }
        return out;
      }
      case OBJECT -> {
        Map<String, Object> props = new LinkedHashMap<>();
        for (int i = 0; i < def.names.length; i++) {
          props.put(def.names[i], node(def.props[i], refDepth));
        }
        List<Object> patterns = new ArrayList<>();
        for (AtDef.PropPattern p : def.patterns) {
          Map<String, Object> pattern = new LinkedHashMap<>();
          pattern.put("source", p.source);
          pattern.put("flags", p.flags);
          Map<String, Object> entry = new LinkedHashMap<>();
          entry.put("pattern", pattern);
          entry.put("def", node(p.node, refDepth));
          patterns.add(entry);
        }
        out.put("props", props);
        out.put("propsPatterns", patterns);
      }
      case ARRAY -> out.put("of", node(def.of, refDepth));
      case UNION, INTERSECTION, TUPLE -> {
        List<Object> items = new ArrayList<>(def.items.length);
        for (AtNode item : def.items) {
          items.add(node(item, refDepth));
        }
        out.put("items", items);
      }
    }
    out.put("tags", def.tags);
    return out;
  }

  private Map<String, Object> shallow(
      AtNode target, int depth, boolean withMetadata, double refDepth) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", target.id == null ? "" : target.id);
    if (withMetadata) {
      out.put("metadata", metadata(target, depth, refDepth));
    }
    return out;
  }

  private Map<String, Object> metadata(AtNode owner, int depth, double refDepth) {
    Map<String, Object> entries = owner.metadata;
    Map<String, Object> overrides =
        options.overrides == null ? null : options.overrides.apply(owner);
    if (overrides != null) {
      entries = new LinkedHashMap<>(entries);
      for (Map.Entry<String, Object> override : overrides.entrySet()) {
        if (override.getValue() == Undefined.INSTANCE) {
          entries.remove(override.getKey());
        } else {
          entries.put(override.getKey(), override.getValue());
        }
      }
    }
    Map<String, Object> out = new LinkedHashMap<>();
    for (Map.Entry<String, Object> entry : entries.entrySet()) {
      if (options.ignore.contains(entry.getKey())) {
        continue;
      }
      Map.Entry<String, Object> kept =
          options.filter == null
              ? entry
              : options.filter.apply(entry.getKey(), entry.getValue(), owner);
      if (kept != null) {
        out.put(kept.getKey(), value(kept.getValue(), depth, refDepth));
      }
    }
    return out;
  }

  private Object value(Object value, int depth, double refDepth) {
    if (value instanceof AtNode target) {
      return shallow(target, depth + 1, depth == 0 && refDepth > 0, refDepth);
    }
    if (value instanceof List<?> list) {
      List<Object> out = new ArrayList<>(list.size());
      list.forEach(item -> out.add(value(item, depth, refDepth)));
      return out;
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new LinkedHashMap<>();
      map.forEach((key, item) -> out.put((String) key, value(item, depth, refDepth)));
      return out;
    }
    return value;
  }

  // What tells two uses of one type apart

  private String fingerprint(AtNode node, double refDepth) {
    StringBuilder out = new StringBuilder();
    node.metadata.forEach(
        (key, value) -> {
          AtJson.write(key, out);
          out.append(':');
          fingerprint(value, out);
          out.append(',');
        });
    out.append('|').append(node.optional).append('|');
    if (refDepth > 0 && node.refTarget != null) {
      fingerprint(node.refTarget, out);
      out.append('.').append(node.refField);
    }
    return out.toString();
  }

  private void fingerprint(Object value, StringBuilder out) {
    if (value instanceof AtNode target) {
      out.append("ref@")
          .append(identities.computeIfAbsent(target.def, def -> identities.size() + 1));
    } else if (value instanceof List<?> list) {
      out.append('[');
      for (Object item : list) {
        fingerprint(item, out);
        out.append(',');
      }
      out.append(']');
    } else if (value instanceof Map<?, ?> map) {
      out.append('[');
      map.forEach(
          (key, item) -> {
            AtJson.write(key, out);
            out.append(':');
            fingerprint(item, out);
            out.append(',');
          });
      out.append(']');
    } else {
      AtJson.write(value, out);
    }
  }
}
