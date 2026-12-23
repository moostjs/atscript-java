package dev.atscript.arbac;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * What parts of a query someone may not use, by their names without the {@code $}: {@code groupBy},
 * {@code with}, {@code search}. For {@code with} and {@code groupBy} it can be a list of what may be
 * named there. What is not mentioned is allowed.
 */
public final class Controls {
  /** No restrictions. */
  public static final Controls ALL = new Controls(Map.of());

  private static final Set<String> LISTED = Set.of("with", "groupBy");

  /** By name what may be named there; nothing at all for a control that is refused. */
  private final Map<String, Gate> gates;

  /** {@code names}: what may be named, or null where the control is refused altogether. */
  record Gate(Set<String> names) {
    static final Gate CLOSED = new Gate(null);

    static Gate of(Collection<String> names) {
      return new Gate(Collections.unmodifiableSet(new TreeSet<>(names)));
    }

    boolean closed() {
      return names == null;
    }
  }

  private Controls(Map<String, Gate> gates) {
    this.gates = gates;
  }

  private Controls with(String control, Gate gate) {
    String name = control.startsWith("$") ? control.substring(1) : control;
    Map<String, Gate> out = new LinkedHashMap<>(gates);
    out.put(name, gate);
    return new Controls(Collections.unmodifiableMap(out));
  }

  Controls without(String control) {
    return with(control, Gate.CLOSED);
  }

  Controls only(String control, Collection<String> names) {
    if (!LISTED.contains(control.startsWith("$") ? control.substring(1) : control)) {
      throw new IllegalArgumentException(
          "\"" + control + "\" can be refused, but not limited to some names: only " + LISTED);
    }
    return with(control, Gate.of(names));
  }

  boolean none() {
    return gates.isEmpty();
  }

  /** The limit on a control, or null for none. */
  Gate gate(String control) {
    return gates.get(control);
  }

  Map<String, Gate> gates() {
    return gates;
  }

  /** What someone with several roles may use: what any of them allows. */
  static Controls union(List<Controls> all) {
    if (all.isEmpty() || all.stream().anyMatch(Controls::none)) {
      return ALL;
    }
    Map<String, Gate> out = new TreeMap<>();
    for (String name : all.get(0).gates.keySet()) {
      // (a role that does not mention it allows it)
      if (all.stream().allMatch(one -> one.gates.containsKey(name))) {
        Set<String> names = new TreeSet<>();
        boolean closed = true;
        for (Controls one : all) {
          Gate gate = one.gates.get(name);
          if (!gate.closed()) {
            closed = false;
            names.addAll(gate.names());
          }
        }
        out.put(name, closed ? Gate.CLOSED : Gate.of(names));
      }
    }
    return new Controls(out);
  }

  /** What both allow. */
  static Controls intersect(Controls a, Controls b) {
    Map<String, Gate> out = new TreeMap<>(a.gates);
    b.gates.forEach((name, gate) -> out.merge(name, gate, Controls::both));
    return new Controls(out);
  }

  private static Gate both(Gate a, Gate b) {
    if (a.closed() || b.closed()) {
      return Gate.CLOSED;
    }
    Set<String> names = new TreeSet<>(a.names());
    names.retainAll(b.names());
    return Gate.of(names);
  }

  @Override
  public boolean equals(Object other) {
    return other instanceof Controls one && gates.equals(one.gates);
  }

  @Override
  public int hashCode() {
    return gates.hashCode();
  }

  @Override
  public String toString() {
    return gates.toString();
  }
}
