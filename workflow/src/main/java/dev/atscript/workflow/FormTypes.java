package dev.atscript.workflow;

import dev.atscript.AtDef;
import dev.atscript.AtNode;
import dev.atscript.AtSerializer;
import dev.atscript.SerializeOptions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** What is known about the types of forms. Decided once for each. */
final class FormTypes {
  private static final String PASS = "wf.context.pass";
  private static final String WITH_DATA = "wf.action.withData";
  private static final String ACTION = "ui.form.action";
  private static final List<String> RELATIONS =
      List.of("db.rel.to", "db.rel.from", "db.rel.via", "db.rel.store");
  private static final SerializeOptions OPTIONS =
      SerializeOptions.DEFAULT.refDepth(0.5).ignore(Set.of(PASS));

  /**
   * The actions a form offers beside being sent.
   *
   * @param plain those that come alone
   * @param withData those that come with what is filled in so far
   */
  record Actions(Set<String> plain, Set<String> withData) {}

  private final Map<AtNode, Map<String, Object>> types = new ConcurrentHashMap<>();
  private final Map<AtNode, Actions> actions = new ConcurrentHashMap<>();

  /** The type as clients get it. What is told of the context stays here. */
  Map<String, Object> of(AtNode form) {
    return types.computeIfAbsent(
        form,
        type -> {
          Map<String, Object> out = AtSerializer.serialize(type, OPTIONS);
          out.remove("ref");
          return frozen(out);
        });
  }

  /**
   * What the client of a form may know of the context: the values the form names.
   *
   * @param nulls whether a value that is null is one: a field of a class always is there
   */
  Map<String, Object> told(AtNode form, Object context, boolean nulls) {
    Map<String, Object> out = new LinkedHashMap<>();
    if (form.meta(PASS) instanceof List<?> names && context instanceof Map<?, ?> known) {
      for (Object name : names) {
        if (known.containsKey(name) && (nulls || known.get(name) != null)) {
          out.put((String) name, known.get(name));
        }
      }
    }
    return out;
  }

  /** (all clients get the same one: nobody is to change it) */
  @SuppressWarnings("unchecked")
  static <T> T frozen(T value) {
    if (value instanceof Map<?, ?> map) {
      Map<Object, Object> out = new LinkedHashMap<>();
      map.forEach((name, item) -> out.put(name, frozen(item)));
      return (T) Collections.unmodifiableMap(out);
    }
    if (value instanceof List<?> list) {
      return (T) Collections.unmodifiableList(new ArrayList<>(list.stream().map(FormTypes::frozen).toList()));
    }
    return value;
  }

  Actions actions(AtNode form) {
    return actions.computeIfAbsent(
        form,
        type -> {
          Actions out = new Actions(new LinkedHashSet<>(), new LinkedHashSet<>());
          collect(type, out, Collections.newSetFromMap(new IdentityHashMap<>()));
          return out;
        });
  }

  private static String withData(AtNode field) {
    return field.meta(WITH_DATA) instanceof String action && !action.isEmpty() ? action : null;
  }

  private static String plain(AtNode field) {
    Object action = field.meta(ACTION);
    if (action instanceof Map<?, ?> labelled) {
      action = labelled.get("id");
    }
    return action instanceof String id && !id.isEmpty() ? id : null;
  }

  /**
   * Whether the action is somewhere in the form, in a row of a list or a variant of a union too. Those
   * are no actions of the form: it could not tell which row.
   */
  static boolean declares(AtNode form, Object action) {
    return declares(form.type(), action, Collections.newSetFromMap(new IdentityHashMap<>()));
  }

  private static boolean declares(AtDef def, Object action, Set<AtDef> seen) {
    if (!seen.add(def)) {
      return false;
    }
    List<AtNode> inner =
        switch (def.kind()) {
          case OBJECT -> def.propNames().stream().map(def::prop).toList();
          case ARRAY -> List.of(def.of());
          case FINAL -> List.of();
          default -> def.items();
        };
    for (AtNode one : inner) {
      String own = withData(one);
      if (own == null) {
        own = plain(one);
      }
      if (own != null && own.equals(action) || declares(one.type(), action, seen)) {
        return true;
      }
    }
    return false;
  }

  private static void collect(AtNode type, Actions out, Set<AtDef> seen) {
    AtDef def = type.type();
    if (def.kind() != AtDef.Kind.OBJECT || !seen.add(def)) {
      return;
    }
    for (String name : def.propNames()) {
      AtNode field = def.prop(name);
      String action = withData(field);
      if (action != null) {
        out.withData.add(action);
        continue;
      }
      action = plain(field);
      if (action != null) {
        out.plain.add(action);
      } else if (RELATIONS.stream().noneMatch(field.metadata()::containsKey)) {
        // (related rows are not the form's own fields)
        collect(field, out, seen);
      }
    }
  }
}
