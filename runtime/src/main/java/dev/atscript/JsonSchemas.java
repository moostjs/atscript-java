package dev.atscript;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Supplier;

/**
 * The JSON Schemas of the models of one build, as the TypeScript side makes them. They are read when
 * the first one is asked for.
 */
public final class JsonSchemas {
  private static final String REF = "#/$defs/";

  private final Supplier<String> source;
  private volatile Map<String, Object> read;

  JsonSchemas(Supplier<String> source) {
    this.source = source;
  }

  private Map<String, Object> read() {
    Map<String, Object> known = read;
    if (known == null) {
      known = object(AtJson.parse(source.get()));
      read = known;
    }
    return known;
  }

  /**
   * The schema of an exported type by {@code <file>#<name>}: for a named object, a {@code $ref} to
   * one of the {@linkplain #definitions() definitions}. Not to be changed.
   */
  Map<String, Object> reference(String type) {
    return object(object(read().get("types")).get(type));
  }

  /**
   * The schemas of all named types, by a name that is unique in this build. They refer to each other
   * by {@code #/$defs/<name>}. Not to be changed.
   */
  public Map<String, Object> definitions() {
    return Collections.unmodifiableMap(object(read().get("defs")));
  }

  /** A schema that needs nothing else: with the definitions it refers to. */
  Map<String, Object> whole(String type) {
    Map<String, Object> schema = reference(type);
    if (schema.size() == 1 && schema.get("$ref") instanceof String ref) {
      schema = object(definitions().get(ref.substring(REF.length())));
    }
    Map<String, Object> out = new LinkedHashMap<>(schema);
    Map<String, Object> used = reached(schema);
    if (!used.isEmpty()) {
      out.put("$defs", used);
    }
    return out;
  }

  /** The definitions a schema refers to, and those these refer to. */
  public Map<String, Object> reached(Object schema) {
    Map<String, Object> out = new TreeMap<>();
    Deque<Object> left = new ArrayDeque<>();
    left.add(schema);
    while (!left.isEmpty()) {
      Object at = left.pop();
      if (at instanceof Map<?, ?> map) {
        left.addAll(map.values().stream().filter(value -> value != null).toList());
      } else if (at instanceof Collection<?> list) {
        list.stream().filter(value -> value != null).forEach(left::add);
      } else if (at instanceof String text && text.startsWith(REF)) {
        // (a reference, or the target of a discriminator)
        String name = text.substring(REF.length());
        Object found = definitions().get(name);
        if (found != null && out.putIfAbsent(name, found) == null) {
          left.add(found);
        }
      }
    }
    return out;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
