package dev.atscript.workflow;

import dev.atscript.AtDef;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.db.Database;
import dev.atscript.db.Rows;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Keeps states in a table of the app, whose model extends {@code AsWfStateRecord}:
 *
 * <pre>{@code
 * import { AsWfStateRecord } from '@atscript/java/workflow-states'
 *
 * @db.table 'workflow_states'
 * export interface WorkflowState extends AsWfStateRecord {
 *     @meta.id
 *     @db.default.uuid
 *     id: string
 * }
 * }</pre>
 *
 * <p>A field with {@code @wf.store.fromContext} gets a value of the context, to find workflows by. An app
 * calls {@link #removeOver} now and then: rows of workflows nobody went on with stay otherwise.
 */
public final class TableStates implements StateStore {
  private static final String EXPIRY = "__wfExpiry";

  /** A field that has a value of the context. */
  private record Copied(String field, String[] path, Class<?> type, boolean optional) {}

  private final Rows<?> rows;
  private final Supplier<String> user;
  private final List<Copied> copied = new ArrayList<>();

  public TableStates(AtType<? extends AtModel> table, Database database) {
    this(table, database, () -> null);
  }

  /** @param user who asks, for {@code createdBy} and {@code lastUpdatedBy}; null for nobody known */
  public TableStates(AtType<? extends AtModel> table, Database database, Supplier<String> user) {
    this.rows = Rows.of(table, database);
    this.user = user;
    AtDef model = table.node().type();
    for (String name : List.of("handle", "schemaId", "state", "expiresAt", "updatedAt")) {
      if (!model.propNames().contains(name)) {
        throw new IllegalArgumentException(
            table.javaType().getSimpleName() + " does not extend AsWfStateRecord: it has no " + name);
      }
    }
    for (String name : model.propNames()) {
      AtNode field = model.prop(name);
      if (field.meta("wf.store.fromContext") instanceof String path && type(field) != null) {
        copied.add(new Copied(name, path.split("\\."), type(field), field.optional()));
      }
    }
  }

  private static Class<?> type(AtNode field) {
    String type = field.type().designType();
    return type == null
        ? null
        : switch (type) {
          case "string" -> String.class;
          case "number" -> Number.class;
          case "boolean" -> Boolean.class;
          default -> null;
        };
  }

  @Override
  public void put(String key, StoredState state, long expiresAt) {
    long now = System.currentTimeMillis();
    String who = user.get();
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("handle", key);
    row.put("schemaId", state.flow());
    Map<String, Object> kept = state.toMap();
    kept.remove("schemaId");
    row.put("state", kept);
    row.put("updatedAt", now);
    row.put("expiresAt", expiresAt == 0 ? null : expiresAt);
    if (who != null) {
      row.put("lastUpdatedBy", who);
    }
    for (Copied one : copied) {
      Object value = value(state.context(), one.path);
      if (one.type.isInstance(value)) {
        row.put(one.field, value);
      } else if (one.optional) {
        row.put(one.field, null);
      }
    }
    Map<String, Object> patch = new LinkedHashMap<>(row);
    patch.remove("handle");
    AtModel before = rows.first(Map.of("handle", key)).orElse(null);
    if (before != null) {
      // (never the time it had: remove tells by it whether the row is still the one it read)
      long last = ((Number) before.toMap().get("updatedAt")).longValue();
      patch.put("updatedAt", Math.max(now, last + 1));
      rows.updateMany(Map.of("handle", key), patch);
      return;
    }
    row.put("createdAt", now);
    if (who != null) {
      row.put("createdBy", who);
    }
    rows.insert(row);
  }

  private static Object value(Object context, String[] path) {
    Object out = context;
    for (String name : path) {
      out = out instanceof Map<?, ?> map ? map.get(name) : null;
    }
    return out;
  }

  @Override
  public StateStrategy.Kept get(String key) {
    return rows.first(Map.of("handle", key)).map(TableStates::kept).orElse(null);
  }

  @Override
  public StateStrategy.Kept remove(String key) {
    AtModel row = rows.first(Map.of("handle", key)).orElse(null);
    if (row == null) {
      return null;
    }
    // (that row, and not one that took its place since: the workflow may wait again under the same key)
    Map<String, Object> values = row.toMap();
    Map<String, Object> same = new LinkedHashMap<>();
    same.put("handle", key);
    same.put("updatedAt", values.get("updatedAt"));
    rows.table().primaryKey().forEach(name -> same.put(name, values.get(name)));
    return rows.removeMany(same) == 1 ? kept(row) : null;
  }

  private static StateStrategy.Kept kept(AtModel row) {
    Map<String, Object> values = row.toMap();
    Map<String, Object> state = new LinkedHashMap<>();
    state.put("schemaId", values.get("schemaId"));
    ((Map<?, ?>) values.get("state")).forEach((name, value) -> state.put((String) name, value));
    StoredState out = StoredState.of(state);
    // (the TypeScript library notes it in the state as well)
    out.meta().remove(EXPIRY);
    Object over = values.get("expiresAt");
    return new StateStrategy.Kept(out, over == null ? 0 : ((Number) over).longValue());
  }

  /**
   * Removes the states of workflows that waited too long, and tells how many there were.
   *
   * @param since how long they are kept after that, as for a look at what went wrong
   */
  public long removeOver(Duration since) {
    long until = System.currentTimeMillis() - since.toMillis();
    return rows.removeMany(Map.of("expiresAt", Map.of("$lte", until)));
  }
}
