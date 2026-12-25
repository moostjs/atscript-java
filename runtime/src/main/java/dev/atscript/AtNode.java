package dev.atscript;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One type as a model uses it: its {@linkplain AtDef structure}, its metadata and whether it may be
 * missing. Immutable, and shared between threads.
 */
public final class AtNode {
  final AtDef def;
  final Map<String, Object> metadata;
  final String id;
  final boolean optional;
  AtNode refTarget;
  String refField;
  Map<String, Object> layout;
  String served;
  JsonSchemas schemas;
  String schemaName;
  private Checks checks;

  /** What {@link Normalizer} found here, 0 before it looked. (Racy on purpose, as checks.) */
  int normalizers;

  AtNode(AtDef def, Map<String, Object> metadata, String id, boolean optional) {
    this.def = def;
    this.metadata = metadata;
    this.id = id;
    this.optional = optional;
  }

  /** The structure of the type. */
  public AtDef type() {
    return def;
  }

  /** The annotations in effect here, by name ({@code meta.label}). */
  public Map<String, Object> metadata() {
    return metadata;
  }

  /** The value of an annotation, or null. */
  public Object meta(String key) {
    return metadata.get(key);
  }

  /** The name of a named type, else null. */
  public String id() {
    return id;
  }

  public boolean optional() {
    return optional;
  }

  /** The named type this one refers to, or null. */
  public AtNode refTarget() {
    return refTarget;
  }

  /** The path of the field a reference such as {@code User.id} names; empty for a whole type. */
  public String refField() {
    return refField;
  }

  /** How a database stores the type, as generated; null for a type that is no table. */
  public Map<String, Object> layout() {
    return layout;
  }

  /**
   * The type as clients get it to build a form from, as JSON; null for a table, or when the classes
   * were generated without a database.
   */
  public String served() {
    return served;
  }

  /**
   * The JSON Schema of an exported type, as {@code toJsonSchema()} gives it in TypeScript. It says
   * what the validator accepts, with labels and descriptions, and holds the types it refers to under
   * {@code $defs}.
   *
   * @throws IllegalStateException for a part of a type, or when it was generated without schemas
   */
  public Map<String, Object> jsonSchema() {
    return requireSchemas().whole(schemaName);
  }

  /** The same as a reference into {@link #schemas()}, where several types share definitions. */
  public Map<String, Object> jsonSchemaReference() {
    return requireSchemas().reference(schemaName);
  }

  /** The JSON Schemas the type is one of, or null as {@link #jsonSchema()} throws. */
  public JsonSchemas schemas() {
    return schemas;
  }

  private JsonSchemas requireSchemas() {
    if (schemas == null) {
      throw new IllegalStateException(
          (id == null ? "The type" : id) + " has no JSON Schema: only exported types have one");
    }
    return schemas;
  }

  /** The type of property {@code name}, or null. */
  public AtNode prop(String name) {
    return def.prop(name);
  }

  /** The type as one that may not be missing. */
  public AtNode required() {
    return optional ? copy(def) : this;
  }

  /** The object type with these properties alone, and no name patterns. */
  public AtNode only(Collection<String> names) {
    AtDef part = new AtDef(def.kind, def.designType, def.literal, def.tags, def.cut);
    String[] kept = names.toArray(String[]::new);
    AtNode[] props = new AtNode[kept.length];
    for (int i = 0; i < kept.length; i++) {
      props[i] = Objects.requireNonNull(def.prop(kept[i]), kept[i]);
    }
    part.props(kept, props, new AtDef.PropPattern[0]);
    return copy(part);
  }

  /** The type without one of its annotations. */
  public AtNode without(String annotation) {
    Map<String, Object> others = new LinkedHashMap<>(metadata);
    others.remove(annotation);
    return copy(def, others, optional);
  }

  private AtNode copy(AtDef def) {
    return copy(def, metadata, false);
  }

  private AtNode copy(AtDef def, Map<String, Object> metadata, boolean optional) {
    AtNode copy = new AtNode(def, metadata, id, optional);
    copy.refTarget = refTarget;
    copy.refField = refField;
    return copy;
  }

  /** A validator with the default options. */
  public Validator validator() {
    return new Validator(this, ValidatorOptions.DEFAULT);
  }

  public Validator validator(ValidatorOptions options) {
    return new Validator(this, options);
  }

  /** The constraints of the metadata. (Racy on purpose: every thread computes the same.) */
  Checks checks() {
    Checks known = checks;
    return known != null ? known : (checks = Checks.of(metadata));
  }

  /** What stands for the type where a reader stops at recursion. */
  Object cutKey() {
    return id != null ? id : def.cut != null ? def.cut : def;
  }
}
