package dev.atscript;

import dev.atscript.internal.JsRegex;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The structure of a type: a primitive or literal, an object, an array, a union, an intersection or
 * a tuple. Several {@linkplain AtNode nodes} may share one.
 */
public final class AtDef {
  /** The kinds of type, with their names in payloads. */
  public enum Kind {
    /** A primitive or a literal. */
    FINAL(""),
    OBJECT("object"),
    ARRAY("array"),
    UNION("union"),
    INTERSECTION("intersection"),
    TUPLE("tuple");

    final String wire;

    Kind(String wire) {
      this.wire = wire;
    }

    static Kind of(String wire) {
      for (Kind kind : values()) {
        if (kind.wire.equals(wire)) {
          return kind;
        }
      }
      throw new IllegalArgumentException("Unknown type kind \"" + wire + "\"");
    }
  }

  /** A property matched by name pattern ({@code [/^x-/]: string}). */
  public static final class PropPattern {
    final String source;
    final String flags;
    final AtNode node;
    final JsRegex regex;

    PropPattern(String source, String flags, AtNode node) {
      this.source = source;
      this.flags = flags;
      this.node = node;
      this.regex = JsRegex.of(source, flags);
    }

    public String source() {
      return source;
    }

    public String flags() {
      return flags;
    }

    public AtNode node() {
      return node;
    }

    public boolean matches(String name) {
      return regex.test(name);
    }
  }

  final Kind kind;
  final String designType;
  final Object literal;
  final List<String> tags;
  final Integer cut;
  final boolean phantom;

  // (set once, while the graph is read: types may refer to each other)
  String[] names = {};
  AtNode[] props = {};
  Map<String, AtNode> byName = Map.of();
  PropPattern[] patterns = {};
  AtNode of;
  AtNode[] items = {};
  private volatile Discriminator discriminator;

  AtDef(Kind kind, String designType, Object literal, List<String> tags, Integer cut) {
    this.kind = kind;
    this.designType = designType;
    this.literal = literal;
    this.tags = tags;
    this.cut = cut;
    this.phantom = "phantom".equals(designType);
  }

  void props(String[] names, AtNode[] props, PropPattern[] patterns) {
    this.names = names;
    this.props = props;
    this.patterns = patterns;
    byName = new HashMap<>(names.length * 2);
    for (int i = 0; i < names.length; i++) {
      byName.put(names[i], props[i]);
    }
  }

  public Kind kind() {
    return kind;
  }

  /** The primitive: {@code string}, {@code number}, {@code decimal}, …; null for other kinds. */
  public String designType() {
    return designType;
  }

  /** The value of a literal type, else null. */
  public Object literal() {
    return literal;
  }

  /** The primitive's tags, such as {@code email}. */
  public List<String> tags() {
    return tags;
  }

  /** The names of an object's properties, in declaration order. */
  public List<String> propNames() {
    return List.of(names);
  }

  /** The type of property {@code name}, or null. */
  public AtNode prop(String name) {
    return byName.get(name);
  }

  public List<PropPattern> propPatterns() {
    return List.of(patterns);
  }

  /** The element type of an array, else null. */
  public AtNode of() {
    return of;
  }

  /** The members of a union, an intersection or a tuple. */
  public List<AtNode> items() {
    return List.of(items);
  }

  Discriminator discriminator() {
    Discriminator known = discriminator;
    return known != null ? known : (discriminator = Discriminator.find(items));
  }
}
