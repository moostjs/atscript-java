package dev.atscript;

import dev.atscript.internal.UserTexts;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** The models of one build, as the Atscript Java plugin writes them. */
public final class AtGraph {
  private static final int VERSION = 1;

  private final Map<String, Map<String, AtNode>> files;

  private final AtNode[] nodes;

  private AtGraph(Map<String, Map<String, AtNode>> files, AtNode[] nodes) {
    this.files = files;
    this.nodes = nodes;
  }

  /** A type by its place in the graph, for generated classes of types without a name. */
  public AtNode node(int index) {
    return nodes[index];
  }

  /** The exported types of each {@code .as} file. */
  public Map<String, Map<String, AtNode>> files() {
    return files;
  }

  /** Type {@code name} of {@code file} ({@code models/order.as}). */
  public AtNode type(String file, String name) {
    AtNode node = files.getOrDefault(file, Map.of()).get(name);
    if (node == null) {
      throw new IllegalArgumentException("No type \"" + name + "\" in \"" + file + "\"");
    }
    return node;
  }

  /** Reads the graph generated next to {@code owner}. */
  public static AtGraph load(Class<?> owner, String resource) {
    return parse(text(owner, resource));
  }

  /** The same with the JSON Schemas of the types, which are read when they are asked for. */
  public static AtGraph load(Class<?> owner, String resource, String schemas) {
    return load(owner, resource).with(() -> text(owner, schemas));
  }

  AtGraph with(Supplier<String> schemas) {
    JsonSchemas all = new JsonSchemas(schemas);
    files.forEach(
        (file, types) ->
            types.forEach(
                (name, node) -> {
                  node.schemas = all;
                  node.schemaName = file + "#" + name;
                }));
    return this;
  }

  private static String text(Class<?> owner, String resource) {
    try (InputStream in = owner.getResourceAsStream(resource)) {
      if (in == null) {
        throw new IllegalStateException(
            "Missing resource " + resource + " of " + owner.getName() + ": generate the models");
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  public static AtGraph parse(String json) {
    Map<String, Object> graph = object(AtJson.parse(json));
    if (!Long.valueOf(VERSION).equals(graph.get("$graph"))) {
      throw new IllegalArgumentException(
          "Unsupported model graph version " + graph.get("$graph") + " (expected " + VERSION + ")");
    }
    List<Object> rawDefs = list(graph.get("defs"));
    List<Object> rawNodes = list(graph.get("nodes"));
    AtDef[] defs = new AtDef[rawDefs.size()];
    for (int i = 0; i < defs.length; i++) {
      defs[i] = def(object(rawDefs.get(i)));
    }
    AtNode[] nodes = new AtNode[rawNodes.size()];
    // (the metadata maps are filled below: a value may refer to any node)
    List<Map<String, Object>> metadata = new ArrayList<>(nodes.length);
    for (int i = 0; i < nodes.length; i++) {
      Map<String, Object> raw = object(rawNodes.get(i));
      Map<String, Object> own = raw.containsKey("m") ? new LinkedHashMap<>() : Map.of();
      metadata.add(own);
      nodes[i] =
          new AtNode(
              defs[index(raw.get("t"))],
              Collections.unmodifiableMap(own),
              (String) raw.get("id"),
              raw.containsKey("opt"));
    }
    for (int i = 0; i < nodes.length; i++) {
      Map<String, Object> raw = object(rawNodes.get(i));
      if (raw.containsKey("m")) {
        for (Map.Entry<String, Object> entry : object(raw.get("m")).entrySet()) {
          metadata.get(i).put(entry.getKey().intern(), value(entry.getValue(), nodes));
        }
      }
      if (raw.containsKey("ref")) {
        List<Object> ref = list(raw.get("ref"));
        nodes[i].refTarget = nodes[index(ref.get(0))];
        nodes[i].refField = (String) ref.get(1);
      }
    }
    for (int i = 0; i < defs.length; i++) {
      link(defs[i], object(rawDefs.get(i)), nodes);
    }
    Map<String, Object> tables = object(graph.getOrDefault("tables", Map.of()));
    for (Object raw : tables.values()) {
      Map<String, Object> layout = object(raw);
      for (Object column : list(layout.get("columns"))) {
        object(column).computeIfPresent("node", (key, at) -> nodes[index(at)]);
      }
      for (Object relation : list(layout.getOrDefault("relations", List.of()))) {
        Map<String, Object> to = object(relation);
        to.computeIfPresent("target", (key, at) -> nodes[index(at)]);
        if (to.get("via") != null) {
          object(to.get("via")).computeIfPresent("target", (key, at) -> nodes[index(at)]);
        }
      }
      if (layout.containsKey("entry")) {
        object(layout.get("entry")).computeIfPresent("target", (key, at) -> nodes[index(at)]);
      }
      Map<String, Object> writes = object(layout.getOrDefault("writes", Map.of()));
      for (String links : List.of("foreignKeys", "references")) {
        for (Object link : list(writes.getOrDefault(links, List.of()))) {
          object(link).computeIfPresent("table", (key, at) -> nodes[index(at)]);
        }
      }
      nodes[index(layout.get("node"))].layout = Collections.unmodifiableMap(layout);
    }
    Map<String, Map<String, AtNode>> files = new LinkedHashMap<>();
    for (Map.Entry<String, Object> file : object(graph.get("files")).entrySet()) {
      Map<String, AtNode> types = new LinkedHashMap<>();
      object(file.getValue()).forEach((name, at) -> types.put(name, nodes[index(at)]));
      files.put(file.getKey(), Collections.unmodifiableMap(types));
    }
    object(graph.getOrDefault("served", Map.of()))
        .forEach(
            (name, type) -> {
              int mark = name.lastIndexOf('#');
              files.get(name.substring(0, mark)).get(name.substring(mark + 1)).served =
                  (String) type;
            });
    UserTexts.add(object(graph.getOrDefault("texts", Map.of())));
    return new AtGraph(Collections.unmodifiableMap(files), nodes);
  }

  private static AtDef def(Map<String, Object> raw) {
    List<String> tags = new ArrayList<>();
    for (Object tag : list(raw.getOrDefault("tags", List.of()))) {
      tags.add((String) tag);
    }
    return new AtDef(
        AtDef.Kind.of((String) raw.get("k")),
        (String) raw.get("d"),
        raw.get("v"),
        List.copyOf(tags),
        raw.get("cut") instanceof Number cut ? cut.intValue() : null);
  }

  private static void link(AtDef def, Map<String, Object> raw, AtNode[] nodes) {
    switch (def.kind) {
      case OBJECT -> {
        List<Object> props = list(raw.get("props"));
        String[] names = new String[props.size()];
        AtNode[] types = new AtNode[names.length];
        for (int i = 0; i < names.length; i++) {
          List<Object> prop = list(props.get(i));
          names[i] = ((String) prop.get(0)).intern();
          types[i] = nodes[index(prop.get(1))];
        }
        List<Object> rawPatterns = list(raw.getOrDefault("patterns", List.of()));
        AtDef.PropPattern[] patterns = new AtDef.PropPattern[rawPatterns.size()];
        for (int i = 0; i < patterns.length; i++) {
          Map<String, Object> p = object(rawPatterns.get(i));
          patterns[i] =
              new AtDef.PropPattern(
                  (String) p.get("s"), (String) p.get("f"), nodes[index(p.get("n"))]);
        }
        def.props(names, types, patterns);
      }
      case ARRAY -> def.of = nodes[index(raw.get("of"))];
      case UNION, INTERSECTION, TUPLE -> {
        List<Object> items = list(raw.get("items"));
        def.items = new AtNode[items.size()];
        for (int i = 0; i < def.items.length; i++) {
          def.items[i] = nodes[index(items.get(i))];
        }
      }
      case FINAL -> {}
    }
  }

  /** An annotation value; {@code {"$type": n}} is a reference to node {@code n}. */
  private static Object value(Object raw, AtNode[] nodes) {
    if (raw instanceof List<?> items) {
      List<Object> out = new ArrayList<>(items.size());
      for (Object item : items) {
        out.add(value(item, nodes));
      }
      return Collections.unmodifiableList(out);
    }
    if (raw instanceof Map) {
      Map<String, Object> map = object(raw);
      if (map.size() == 1 && map.containsKey("$type")) {
        return nodes[index(map.get("$type"))];
      }
      Map<String, Object> out = new LinkedHashMap<>();
      map.forEach((key, item) -> out.put(key, value(item, nodes)));
      return Collections.unmodifiableMap(out);
    }
    return raw;
  }

  private static int index(Object raw) {
    return ((Number) raw).intValue();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Object> list(Object raw) {
    return (List<Object>) raw;
  }
}
