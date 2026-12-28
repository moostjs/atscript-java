package dev.atscript.spring;

import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.WriteAction;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * What is stored of the rows users send to an {@link AtPresetsController}. There are presets, what a
 * user chose for a table ({@code userConf}), and what they chose for an app ({@code appConf}).
 */
final class PresetWrites {
  private static final String PRESET = "preset";
  private static final String FOR_TABLE = "userConf";
  private static final String FOR_APP = "appConf";

  /** Presets that come with the UI are not stored. */
  private static final String SYSTEM = "sys:";

  /** What the ids of rows start with that are made here. */
  private static final List<String> RESERVED = List.of(SYSTEM, "uc:", "ac:");

  /** In the order the UI shows them. */
  static final List<String> ASPECTS =
      List.of("columns", "filters", "filterOps", "sorters", "itemsPerPage", "grouping", "charts");

  private static final List<String> FIXED = List.of("user", "app", "tableKey");
  private static final List<String> OF_PRESETS =
      List.of("public", "label", "publicLabel", "aspects");

  private final Rows<?> rows;
  private final AtPresetsController<?> controller;

  PresetWrites(Rows<?> rows, AtPresetsController<?> controller) {
    this.rows = rows;
    this.controller = controller;
  }

  Object sent(WriteAction action, Object body) {
    String user = controller.user();
    boolean many = body instanceof List;
    if (!many && !(body instanceof Map)) {
      return body;
    }
    if (many || action == WriteAction.REPLACE) {
      String name = action.name().toLowerCase(java.util.Locale.ROOT) + (many ? "Many" : "");
      throw refused(
          405,
          "Method Not Allowed",
          "Action '" + name + "' is not supported; use insert or update one row at a time",
          "action_unsupported",
          Map.of());
    }
    Map<String, Object> row = new LinkedHashMap<>(object(body));
    if (action == WriteAction.INSERT) {
      insert(user, row);
    } else {
      update(user, row);
    }
    String label = controller.userLabel(user);
    if (label == null) {
      row.remove("userLabel");
    } else {
      row.put("userLabel", label);
    }
    return row;
  }

  void removing(String id) {
    String user = controller.user();
    require(id, "id must be a string", "missing_scope");
    own(user, id);
  }

  // ── A new row ─────────────────────────────────────────────────────────────

  private void insert(String user, Map<String, Object> row) {
    long now = System.currentTimeMillis();
    row.put("user", user);
    row.put("updatedAt", now);
    if (!(row.get("createdAt") instanceof Number)) {
      row.put("createdAt", now);
    }
    Object type = row.get("type");
    if (!PRESET.equals(type) && !FOR_TABLE.equals(type) && !FOR_APP.equals(type)) {
      throw wrong("type must be 'preset', 'userConf', or 'appConf'", "invalid_type");
    }
    String app = require(row.get("app"), "'app' is required", "missing_scope");
    if (type.equals(FOR_APP)) {
      row.remove("tableKey");
      row.put("id", "ac:" + user + ":" + app);
      OF_PRESETS.forEach(row::remove);
      return;
    }
    String tableKey =
        require(
            row.get("tableKey"),
            "'tableKey' is required for preset / userConf rows",
            "missing_scope");
    if (type.equals(FOR_TABLE)) {
      row.put("id", "uc:" + user + ":" + app + ":" + tableKey);
      OF_PRESETS.forEach(row::remove);
      forget(user, app, tableKey, row);
      return;
    }
    if (row.get("id") instanceof String id && !id.isEmpty()) {
      for (String prefix : RESERVED) {
        if (id.startsWith(prefix)) {
          throw wrong(
              "Reserved id namespace '" + prefix + "'; server owns these ids", "reserved_id");
        }
      }
    } else {
      row.put("id", UUID.randomUUID().toString());
    }
    String label = label(row.get("data"));
    boolean shared = Boolean.TRUE.equals(row.get("public"));
    row.put("label", label);
    row.put("publicLabel", shared ? label : null);
    if (shared) {
      publish(user, app, tableKey);
    }
    count(user, app, tableKey);
    if (shared) {
      name(app, tableKey, label, row.get("id"));
    }
    row.put("aspects", aspects(row.get("data")));
  }

  // ── A change ──────────────────────────────────────────────────────────────

  private void update(String user, Map<String, Object> row) {
    String id = require(row.get("id"), "Update payload must include 'id'", "missing_id");
    Map<String, Object> before = own(user, id);
    Object type = before.get("type");
    if (row.containsKey("type") && !type.equals(row.get("type"))) {
      throw wrong("Field 'type' is immutable after create", "type_immutable");
    }
    for (String field : FIXED) {
      if (row.containsKey(field) && !Objects.equals(row.get(field), before.get(field))) {
        throw wrong("Field '" + field + "' is immutable after create", "identity_immutable");
      }
    }
    // (a change of a part keeps the others; what is no object is refused later)
    Map<String, Object> data = new LinkedHashMap<>();
    if (before.get("data") instanceof Map<?, ?>) {
      data.putAll(object(before.get("data")));
    }
    if (row.containsKey("data")) {
      Object changes = row.get("data");
      if (changes instanceof Map<?, ?>) {
        data.putAll(object(changes));
      }
      if (changes == null || changes instanceof Map<?, ?>) {
        row.put("data", data);
      }
    }
    if (!type.equals(PRESET)) {
      OF_PRESETS.forEach(row::remove);
      if (type.equals(FOR_APP)) {
        row.remove("tableKey");
      } else if (!Objects.equals(
          data.get("defaultPresetId"), object(before.get("data")).get("defaultPresetId"))) {
        forget(user, (String) before.get("app"), (String) before.get("tableKey"), row);
      }
      return;
    }
    String app = (String) before.get("app");
    String tableKey = (String) before.get("tableKey");
    boolean was = Boolean.TRUE.equals(before.get("public"));
    boolean shared = row.get("public") == null ? was : Boolean.TRUE.equals(row.get("public"));
    String label = label(data);
    row.put("label", label);
    row.put("publicLabel", shared ? label : null);
    if (shared && !was) {
      publish(user, app, tableKey);
    }
    if (shared && !(was && label.equals(before.get("label")))) {
      name(app, tableKey, label, id);
    }
    if (row.get("data") == data && data.containsKey("content")) {
      row.put("aspects", aspects(data));
    } else {
      // (it follows from the content alone)
      row.remove("aspects");
    }
  }

  // ── What a row must meet ──────────────────────────────────────────────────

  /** A row of the user. One of someone else is answered as if there were none. */
  private Map<String, Object> own(String user, String id) {
    if (id.startsWith(SYSTEM)) {
      throw wrong(
          "Reserved id namespace; system presets are synthetic and not persisted", "reserved_id");
    }
    return rows.first(Map.of("id", id))
        .map(row -> row.toMap())
        .filter(row -> user.equals(row.get("user")))
        .orElseThrow(
            () -> refused(404, "Not Found", "Preset not found", "preset_not_found", Map.of()));
  }

  private void publish(String user, String app, String tableKey) {
    if (!controller.canPublish(app, tableKey, user)) {
      throw refused(
          403,
          "Forbidden",
          "Forbidden — current user cannot publish presets in this scope",
          "publish_forbidden",
          Map.of());
    }
  }

  private void count(String user, String app, String tableKey) {
    int limit = controller.presetLimit(app, tableKey, user);
    long count =
        rows.count(Map.of("type", PRESET, "user", user, "app", app, "tableKey", tableKey));
    if (count >= limit) {
      Map<String, Object> more = new LinkedHashMap<>();
      more.put("limit", limit);
      more.put("count", count);
      throw refused(
          409,
          "Conflict",
          "Preset limit reached (" + count + "/" + limit + ")",
          "preset_limit_reached",
          more);
    }
  }

  /** (the index of the table refuses the second of two that come at the same time) */
  private void name(String app, String tableKey, String label, Object id) {
    if (!label.isEmpty()
        && rows.count(
                Map.of(
                    "type", PRESET, "public", true, "app", app, "tableKey", tableKey, "label",
                    label, "id", Map.of("$ne", id)))
            > 0) {
      throw refused(
          409,
          "Conflict",
          "Public preset \"" + label + "\" already exists",
          "public_name_conflict",
          Map.of());
    }
  }

  /** Leaves out the preset to start with where the user cannot have it. */
  private void forget(String user, String app, String tableKey, Map<String, Object> row) {
    if (!(row.get("data") instanceof Map<?, ?> data)
        || !(data.get("defaultPresetId") instanceof String id)
        || id.isEmpty()
        || id.startsWith(SYSTEM)) {
      return;
    }
    boolean there =
        rows.count(
                Map.of(
                    "id", id, "type", PRESET, "app", app, "tableKey", tableKey, "$or",
                    List.of(Map.of("user", user), Map.of("public", true))))
            > 0;
    if (!there) {
      Map<String, Object> rest = new LinkedHashMap<>(object(data));
      rest.remove("defaultPresetId");
      row.put("data", rest);
    }
  }

  private static String label(Object data) {
    return data instanceof Map<?, ?> map && map.get("label") instanceof String label ? label : "";
  }

  private static List<String> aspects(Object data) {
    return data instanceof Map<?, ?> map && map.get("content") instanceof Map<?, ?> content
        ? ASPECTS.stream().filter(content::containsKey).toList()
        : List.of();
  }

  static String require(Object value, String message, String code) {
    if (value instanceof String text && !text.isEmpty()) {
      return text;
    }
    throw wrong(message, code);
  }

  static RequestException wrong(String message, String code) {
    return refused(400, "Bad Request", message, code, Map.of());
  }

  private static RequestException refused(
      int status, String reason, String message, String code, Map<String, Object> more) {
    return RequestException.refused(status, reason, message, code, more);
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object value) {
    return (Map<String, Object>) value;
  }
}
