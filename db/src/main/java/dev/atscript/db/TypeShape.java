package dev.atscript.db;

import dev.atscript.AtDef.Kind;
import dev.atscript.AtNode;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** What a type means to a table: its value beside null, its relations, its write-only fields. */
final class TypeShape {
  private static final List<String> RELATIONS =
      List.of("db.rel.to", "db.rel.from", "db.rel.via", "db.rel.store");

  /** Found once for each type. (Types live as long as the graph they are of.) */
  private static final Map<AtNode, Set<String>> WRITE_ONLY =
      Collections.synchronizedMap(new WeakHashMap<>());

  private TypeShape() {}

  static boolean relation(AtNode type) {
    for (String key : RELATIONS) {
      if (type.metadata().containsKey(key)) {
        return true;
      }
    }
    return false;
  }

  /** The one member of a union that is not null or undefined; null for other types. */
  static AtNode soleMember(AtNode type) {
    if (type.type().kind() != Kind.UNION) {
      return null;
    }
    Set<AtNode> members = Collections.newSetFromMap(new IdentityHashMap<>());
    collect(type, members, 0);
    return members.size() == 1 ? members.iterator().next() : null;
  }

  private static void collect(AtNode type, Set<AtNode> members, int depth) {
    if (type.type().kind() == Kind.UNION && depth < 8) {
      type.type().items().forEach(item -> collect(item, members, depth + 1));
    } else if (!"null".equals(type.type().designType())
        && !"undefined".equals(type.type().designType())) {
      members.add(type);
    }
  }

  /** The object type of a value kept as an object, else null. */
  private static AtNode objectOf(AtNode type) {
    AtNode sole = soleMember(type);
    AtNode value = sole == null ? type : sole;
    return value.type().kind() == Kind.OBJECT ? value : null;
  }

  /**
   * The names of the fields right in a value whose fields are stored one by one, so that a write can
   * leave some as they are. None for one that is stored as a whole: a list, {@code @db.json}, a union
   * of several objects.
   */
  static List<String> parts(AtNode type) {
    if (type.metadata().containsKey("db.json") || type.metadata().containsKey("db.encrypted")) {
      return List.of();
    }
    AtNode object = objectOf(type);
    return object == null ? List.of() : List.copyOf(object.type().propNames());
  }

  /** The type of a field inside such a value, or null. */
  static AtNode part(AtNode type, String name) {
    return parts(type).contains(name) ? objectOf(type).prop(name) : null;
  }

  /** The paths of write-only fields below a type, and of the objects holding one. */
  static Set<String> writeOnly(AtNode root) {
    Set<String> known = WRITE_ONLY.get(root);
    if (known == null) {
      Set<String> out = new LinkedHashSet<>();
      AtNode object = objectOf(root);
      if (object != null) {
        visit(object, "", false, out, Collections.newSetFromMap(new IdentityHashMap<>()));
      }
      WRITE_ONLY.put(root, known = out);
    }
    return known;
  }

  private static boolean visit(
      AtNode type, String prefix, boolean sealed, Set<String> out, Set<Object> open) {
    if (!open.add(type.type())) {
      return false;
    }
    boolean holds = false;
    for (String name : type.type().propNames()) {
      AtNode prop = type.prop(name);
      if (relation(prop)) {
        continue;
      }
      Map<String, Object> meta = prop.metadata();
      String path = prefix + name;
      boolean own = sealed || meta.containsKey("db.writeOnly");
      AtNode object =
          meta.containsKey("db.json") || meta.containsKey("db.encrypted") ? null : objectOf(prop);
      boolean inner = object != null && visit(object, path + ".", own, out, open);
      if (own || inner) {
        out.add(path);
        holds = true;
      }
    }
    open.remove(type.type());
    return holds;
  }

  /** The properties of an array's items that tell them apart. */
  static List<String> itemKeys(AtNode array) {
    AtNode of = array == null ? null : array.type().of();
    return of == null || of.type().kind() != Kind.OBJECT
        ? List.of()
        : of.type().propNames().stream()
            .filter(name -> of.prop(name).metadata().containsKey("expect.array.key"))
            .toList();
  }
}
