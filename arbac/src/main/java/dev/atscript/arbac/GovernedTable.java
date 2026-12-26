package dev.atscript.arbac;

import dev.atscript.AtDef;
import dev.atscript.AtNode;
import dev.atscript.db.AtTable;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * A table, a view or a fixed list that clients are served, and what roles call it.
 *
 * @param type its model
 * @param table null for a fixed list
 * @param resource the resource its actions belong to
 * @param others the names of actions that are called something else than they are, or belong to
 *     another resource
 */
public record GovernedTable(
    AtNode type, AtTable table, String resource, Map<String, Name> others) {
  static final Set<String> WRITES =
      Set.of("insert", "update", "replace", "remove", "removeComposite");

  static final Set<String> READS =
      Set.of(
          "query", "pages", "geo", "getOne", "getOneComposite", "meta", "metaForm", "metaActions");

  /** What a rule is about. */
  public record Name(String resource, String action) {}

  public GovernedTable {
    others = Map.copyOf(others);
  }

  public GovernedTable(AtTable table, String resource) {
    this(table.type(), table, resource, Map.of());
  }

  Name name(String action) {
    Name other = others.get(action);
    return other == null ? new Name(resource, action) : other;
  }

  List<String> fieldsIn(String path) {
    return table == null ? List.of() : table.fieldsIn(path);
  }

  /** What there is, to find those that serve the rows of a model. */
  public static final class Registry {
    private final Map<String, List<GovernedTable>> byType = new HashMap<>();
    private final Map<String, List<GovernedTable>> byEntry = new HashMap<>();
    private final Map<String, Object> known = new ConcurrentHashMap<>();

    public Registry(List<GovernedTable> tables) {
      for (GovernedTable one : tables) {
        byType.computeIfAbsent(one.type.id(), id -> new ArrayList<>()).add(one);
        if (one.table != null && one.table.entry() != null) {
          byEntry
              .computeIfAbsent(one.table.entry().type().id(), id -> new ArrayList<>())
              .add(one);
        }
      }
    }

    /** What is found out once about the tables, by a name for it. */
    @SuppressWarnings("unchecked")
    <T> T known(String name, Supplier<T> find) {
      Object found = known.get(name);
      if (found == null) {
        found = find.get();
        known.put(name, found);
      }
      return (T) found;
    }

    /**
     * Whether the rows of a model are those of a table or a view, and not only part of others.
     *
     * @param from a type that refers to the model
     */
    boolean rows(String type, AtNode from) {
      return !serving(type).isEmpty()
          || known("rows " + from.id(), () -> rowsFrom(from)).contains(type);
    }

    /** The models of tables and views that a type refers to. */
    private static Set<String> rowsFrom(AtNode type) {
      Set<String> out = new HashSet<>();
      Set<AtNode> seen = Collections.newSetFromMap(new IdentityHashMap<>());
      Deque<AtNode> next = new ArrayDeque<>(List.of(type));
      while (!next.isEmpty()) {
        AtNode node = next.pop();
        if (!seen.add(node)) {
          continue;
        }
        // (a field of the type has the name of the type, and annotations of its own)
        boolean use = node.refTarget() != null && Objects.equals(node.refTarget().id(), node.id());
        if (node.id() != null
            && !use
            && node.metadata().keySet().stream()
                .anyMatch(key -> key.startsWith("db.") && !key.equals("db.http.path"))) {
          out.add(node.id());
        }
        AtDef def = node.type();
        def.propNames().forEach(name -> next.add(def.prop(name)));
        def.propPatterns().forEach(pattern -> next.add(pattern.node()));
        next.addAll(def.items());
        if (def.of() != null) {
          next.add(def.of());
        }
        if (node.refTarget() != null) {
          next.add(node.refTarget());
        }
      }
      return out;
    }

    /**
     * Those the model with this id is served by: its own, or else the views that stand in for a
     * table, as they write to it.
     */
    List<GovernedTable> serving(String type) {
      List<GovernedTable> own = byType.get(type);
      return own != null ? own : byEntry.getOrDefault(type, List.of());
    }
  }
}
