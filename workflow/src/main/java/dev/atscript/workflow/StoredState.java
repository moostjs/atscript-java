package dev.atscript.workflow;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A workflow that waits, as it is kept.
 *
 * @param flow its id
 * @param context what it knows, as plain JSON values
 * @param indexes where it waits
 * @param meta what is noted about the state; the names {@code outlet}, {@code restores} and those with
 *     two underscores before them are the library's
 */
public record StoredState(
    String flow, Object context, List<Integer> indexes, Map<String, Object> meta) {
  /** (without what the workflow knows) */
  @Override
  public String toString() {
    return "StoredState[flow=" + flow + ", indexes=" + indexes + "]";
  }

  /** As the TypeScript library keeps it. */
  Map<String, Object> toMap() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("schemaId", flow);
    out.put("context", context);
    out.put("indexes", indexes);
    out.put("meta", meta);
    return out;
  }

  /** The state, or null for a value that is none. */
  @SuppressWarnings("unchecked")
  static StoredState of(Object value) {
    if (!(value instanceof Map<?, ?> map)
        || !(map.get("schemaId") instanceof String flow)
        || !(map.get("indexes") instanceof List<?> places)) {
      return null;
    }
    List<Integer> indexes = new ArrayList<>();
    for (Object place : places) {
      indexes.add(((Number) place).intValue());
    }
    Map<String, Object> meta =
        map.get("meta") instanceof Map<?, ?> noted
            ? new LinkedHashMap<>((Map<String, Object>) noted)
            : new LinkedHashMap<>();
    return new StoredState(flow, map.get("context"), indexes, meta);
  }
}
