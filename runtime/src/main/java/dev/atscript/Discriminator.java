package dev.atscript;

import java.util.ArrayList;
import java.util.List;

/**
 * The property that tells the object branches of a union apart: a required literal with a different
 * value in each. The other branches must reject every object.
 */
final class Discriminator {
  static final Discriminator NONE = new Discriminator(null, null, null);

  final String property;

  /** The object branches, as indexes of the union's items, with their literals. */
  final int[] branches;

  final Object[] literals;

  private Discriminator(String property, int[] branches, Object[] literals) {
    this.property = property;
    this.branches = branches;
    this.literals = literals;
  }

  /** The position in {@link #branches} of the branch {@code tag} picks, or -1. */
  int pick(Object tag) {
    for (int i = 0; i < literals.length; i++) {
      if (Js.same(literals[i], tag)) {
        return i;
      }
    }
    return -1;
  }

  static Discriminator find(AtNode[] items) {
    List<Integer> objects = new ArrayList<>();
    for (int i = 0; i < items.length; i++) {
      AtDef def = items[i].def;
      switch (def.kind) {
        case OBJECT -> objects.add(i);
        case FINAL -> {
          if ("any".equals(def.designType) || def.phantom) {
            return NONE;
          }
        }
        case UNION, INTERSECTION -> {
          return NONE;
        }
        case ARRAY, TUPLE -> {}
      }
    }
    if (objects.size() < 2) {
      return NONE;
    }
    Discriminator found = NONE;
    for (String name : items[objects.get(0)].def.names) {
      Discriminator candidate = by(name, items, objects);
      if (candidate != null) {
        if (found != NONE) {
          // (two such properties: ambiguous)
          return NONE;
        }
        found = candidate;
      }
    }
    if (found != NONE) {
      for (int branch : found.branches) {
        if (items[branch].def.prop(found.property).optional) {
          return NONE;
        }
      }
    }
    return found;
  }

  private static Discriminator by(String name, AtNode[] items, List<Integer> objects) {
    int[] branches = new int[objects.size()];
    Object[] literals = new Object[branches.length];
    for (int i = 0; i < branches.length; i++) {
      branches[i] = objects.get(i);
      AtNode prop = items[branches[i]].def.prop(name);
      if (prop == null || prop.def.literal == null) {
        return null;
      }
      literals[i] = prop.def.literal;
      for (int j = 0; j < i; j++) {
        if (Js.same(literals[j], literals[i])) {
          return null;
        }
      }
    }
    return new Discriminator(name, branches, literals);
  }
}
