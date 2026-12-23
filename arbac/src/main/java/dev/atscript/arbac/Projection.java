package dev.atscript.arbac;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;

/**
 * Which fields there are for someone: all, only some, or all except some. A path ({@code address})
 * stands for everything inside it too ({@code address.city}).
 */
public final class Projection {
  enum Mode {
    ALL,
    ONLY,
    EXCEPT
  }

  /** Every field. */
  public static final Projection ALL = new Projection(Mode.ALL, Set.of());

  /** No field at all. */
  static final Projection NONE = new Projection(Mode.ONLY, Set.of());

  /** Deeper than this no model is looked into. */
  private static final int MAX_DEPTH = 32;

  final Mode mode;
  final Set<String> paths;

  private Projection(Mode mode, Set<String> paths) {
    this.mode = mode;
    this.paths = paths;
  }

  /** Only these fields. */
  public static Projection only(Collection<String> paths) {
    return of(Mode.ONLY, paths);
  }

  /** All fields but these. */
  public static Projection except(Collection<String> paths) {
    return of(Mode.EXCEPT, paths);
  }

  private static Projection of(Mode mode, Collection<String> paths) {
    return paths.isEmpty()
        ? ALL
        : new Projection(mode, Collections.unmodifiableSet(new LinkedHashSet<>(paths)));
  }

  /**
   * Whether the field at {@code path} is there. An object is there as soon as one of the fields in it
   * is.
   */
  public boolean allows(String path) {
    return switch (mode) {
      case ALL -> true;
      case EXCEPT -> !covers(paths, path);
      case ONLY -> covers(paths, path) || paths.stream().anyMatch(one -> inside(one, path));
    };
  }

  /** Whether {@code path} is below {@code around}. */
  static boolean inside(String path, String around) {
    return path.length() > around.length()
        && path.charAt(around.length()) == '.'
        && path.startsWith(around);
  }

  /** Whether {@code path} or an object around it is among {@code paths}. */
  static boolean covers(Set<String> paths, String path) {
    if (paths.contains(path)) {
      return true;
    }
    for (int dot = path.lastIndexOf('.'); dot > 0; dot = path.lastIndexOf('.', dot - 1)) {
      if (paths.contains(path.substring(0, dot))) {
        return true;
      }
    }
    return false;
  }

  /** What there is for someone with several roles: a field any of them shows. */
  static Projection union(List<Projection> all) {
    if (all.isEmpty() || all.stream().anyMatch(one -> one.mode == Mode.ALL)) {
      return ALL;
    }
    Set<String> shown = new TreeSet<>();
    List<Set<String>> hidden = new ArrayList<>();
    for (Projection one : all) {
      if (one.mode == Mode.ONLY) {
        shown.addAll(one.paths);
      } else {
        hidden.add(one.paths);
      }
    }
    if (hidden.isEmpty()) {
      return shown.isEmpty() ? NONE : only(shown);
    }
    // (a role that shows a field inside an object the others hide does not show it: which fields
    // would remain hidden, only the model tells)
    Set<String> out = new TreeSet<>();
    hidden.stream()
        .flatMap(Set::stream)
        .filter(path -> hidden.stream().allMatch(one -> covers(one, path)))
        .filter(path -> !covers(shown, path))
        .forEach(out::add);
    return except(out);
  }

  /**
   * The fields that are there for both, or null when there is none.
   *
   * @param children gives the paths of the fields right in an object, none for another field. Without
   *     knowing them an object that is shown by one and partly hidden by the other is left out
   */
  static Projection intersect(
      Projection a, Projection b, Function<String, List<String>> children) {
    if (a.mode == Mode.ALL) {
      return b;
    }
    if (b.mode == Mode.ALL) {
      return a;
    }
    Set<String> out = new LinkedHashSet<>();
    if (a.mode == Mode.EXCEPT && b.mode == Mode.EXCEPT) {
      out.addAll(a.paths);
      out.addAll(b.paths);
      return except(out);
    }
    if (a.mode == Mode.ONLY && b.mode == Mode.ONLY) {
      for (String path : a.paths) {
        if (covers(b.paths, path)) {
          out.add(path);
        } else {
          b.paths.stream().filter(one -> inside(one, path)).forEach(out::add);
        }
      }
    } else {
      Projection only = a.mode == Mode.ONLY ? a : b;
      Projection except = a.mode == Mode.ONLY ? b : a;
      only.paths.forEach(path -> subtract(path, except.paths, children, 0, out));
    }
    return out.isEmpty() ? null : only(out);
  }

  private static void subtract(
      String path,
      Set<String> hidden,
      Function<String, List<String>> children,
      int depth,
      Set<String> out) {
    if (covers(hidden, path)) {
      return;
    }
    if (hidden.stream().noneMatch(one -> inside(one, path))) {
      out.add(path);
    } else if (depth < MAX_DEPTH) {
      children.apply(path).forEach(child -> subtract(child, hidden, children, depth + 1, out));
    }
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof Projection one && mode == one.mode && paths.equals(one.paths);
  }

  @Override
  public int hashCode() {
    return Objects.hash(mode, paths);
  }

  @Override
  public String toString() {
    return mode == Mode.ALL ? "ALL" : mode + " " + paths;
  }
}
