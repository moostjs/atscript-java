package dev.atscript;

import java.util.Map;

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

  /** The type of property {@code name}, or null. */
  public AtNode prop(String name) {
    return def.prop(name);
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
