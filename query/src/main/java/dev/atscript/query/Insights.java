package dev.atscript.query;

import dev.atscript.Undefined;
import java.util.AbstractMap;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The fields a query reads, each with the operators it is read by: comparison operators, {@code
 * $select}, {@code $order}, {@code $groupBy}, {@code $having}, {@code $with}, {@code $bucket} and
 * the names of aggregate functions. Read-only, in the order the query names the fields.
 *
 * <p>A type of its own, so that insights a client sends inside a query (a plain object) are never
 * taken for computed ones.
 */
public final class Insights extends AbstractMap<String, Set<String>> {
  private final Map<String, Set<String>> fields = new LinkedHashMap<>();

  /** The same sets, read-only. */
  private final Map<String, Set<String>> view = new LinkedHashMap<>();

  Insights() {}

  void add(String field, String op) {
    Set<String> ops = fields.get(field);
    if (ops == null) {
      ops = new LinkedHashSet<>();
      fields.put(field, ops);
      view.put(field, Collections.unmodifiableSet(ops));
    }
    ops.add(op);
  }

  @Override
  public Set<Entry<String, Set<String>>> entrySet() {
    return Collections.unmodifiableMap(view).entrySet();
  }

  @Override
  public Set<String> get(Object field) {
    return view.get(field);
  }

  @Override
  public boolean containsKey(Object field) {
    return view.containsKey(field);
  }

  /**
   * The insights of a filter and its controls.
   *
   * <ul>
   *   <li>The condition of an aggregate ({@code $where}) is reported like the filter, so a check of
   *       the filterable fields covers it.
   *   <li>Of a two-level aggregate ({@code $from}) both levels are reported, except the names that
   *       are aliases of either level: they are no fields of the table.
   *   <li>What cannot be read (a malformed filter, an unknown {@code $select} entry, a {@code $from}
   *       below the top level) is reported under the name of the control, with itself as the
   *       operator. No field starts with {@code $}, so a check of the fields refuses the query.
   * </ul>
   *
   * <p>Never throws for a malformed query. The insights of each {@code $with} relation are stored in
   * its entry, as {@code insights}, when the entry can be changed.
   */
  public static Insights compute(Object filter, Object controls) {
    return new Collector().collect(filter, controls, true);
  }

  /** The insights a parsed query holds, else computed ones. */
  public static Insights of(Map<String, ?> query) {
    return query.get("insights") instanceof Insights known
        ? known
        : compute(query.get("filter"), query.get("controls"));
  }

  @FunctionalInterface
  private interface Capture {
    void add(String field, String op);

    /** Reports the control {@code name} as unreadable. */
    default void unreadable(String name) {
      add(name, name);
    }
  }

  /** Walks one query. */
  private static final class Collector {
    /** Relations inside each other: each takes stack, and repeats the paths of those below it. */
    private static final int MAX_DEPTH = 100;

    private int depth;

    Insights collect(Object filter, Object rawControls, boolean top) {
      Insights out = new Insights();
      if (filter != null && filter != Undefined.INSTANCE) {
        walk(filter, filterVisitor(out::add), "$filter", out::add);
      }
      Map<String, Object> controls = Values.object(rawControls);
      if (controls == null) {
        return out;
      }
      Object from = Values.get(controls, "$from");
      if (from == Undefined.INSTANCE) {
        level(controls, out::add, out);
        return out;
      }
      Map<String, Object> stage = Values.object(from);
      if (top && stage != null) {
        level(stage, out::add, out);
        Set<String> aliases = new HashSet<>();
        aliases(stage.get("$select"), aliases);
        aliases(controls.get("$select"), aliases);
        level(
            controls,
            (field, op) -> {
              if (!aliases.contains(field)) {
                out.add(field, op);
              }
            },
            out);
      } else {
        out.add("$from", "$from");
        if (stage != null) {
          level(stage, out::add, out);
        }
        level(controls, out::add, out);
      }
      return out;
    }

    private FilterVisitor<Void> filterVisitor(Capture capture) {
      return new Leaves() {
        @Override
        public Void comparison(String field, String op, Object value) {
          capture.add(field, op);
          return null;
        }

        @Override
        public Void relation(String field, String op, Map<String, Object> operand) {
          capture.add(field, op);
          if (operand != null) {
            if (depth >= MAX_DEPTH) {
              throw new IllegalArgumentException("Relations are nested too deeply");
            }
            depth++;
            prefixed(field, collect(operand, null, false), capture);
            depth--;
          }
          return null;
        }
      };
    }

    private void walk(
        Object filter, FilterVisitor<Void> visitor, String marker, Capture unreadable) {
      if (!Filters.isPlainObject(filter)) {
        unreadable.unreadable(marker);
        return;
      }
      try {
        Filters.walk(filter, visitor);
      } catch (IllegalArgumentException e) {
        unreadable.unreadable(marker);
      }
    }

    /** Reports the controls of one level. What is unreadable goes to {@code out}, never filtered. */
    private void level(Map<String, Object> controls, Capture capture, Insights out) {
      Capture all = out::add;
      FilterVisitor<Void> visitor = filterVisitor(capture);
      Object select = Values.get(controls, "$select");
      Map<String, List<?>> sources = Aggregates.aliasSources(select, Aggregates::isComputed);
      Set<Object> expressions = new HashSet<>();
      if (select instanceof List<?> entries) {
        for (Object entry : entries) {
          selected(entry, capture, all, visitor, expressions);
        }
      } else if (Filters.isPlainObject(select)) {
        Values.keys(select).forEach(field -> capture.add(field, "$select"));
      } else if (Values.defined(select)) {
        all.unreadable("$select");
      }

      // (an alias is reported as the fields it reads; an expression's have been reported already)
      Capture source =
          (name, op) -> {
            if (!expressions.contains(name)) {
              List<?> fields = sources.get(name);
              (fields == null ? List.of(name) : fields).forEach(f -> capture.add((String) f, op));
            }
          };

      Object groupBy = Values.get(controls, "$groupBy");
      if (groupBy instanceof List<?> names) {
        for (Object name : names) {
          if (name instanceof String s) {
            source.add(s, "$groupBy");
          }
        }
      } else if (groupBy instanceof String s) {
        source.add(s, "$groupBy");
      } else if (Values.defined(groupBy)) {
        all.unreadable("$groupBy");
      }

      Object having = Values.get(controls, "$having");
      if (Values.defined(having)) {
        walk(having, havingVisitor(capture, source), "$having", all);
      }

      order(controls, "$sort", source, all);
      order(controls, "$rowOrder", capture, all);

      Object with = Values.get(controls, "$with");
      if (with instanceof List<?> relations) {
        relations.forEach(relation -> related(relation, capture, all));
      } else if (Values.defined(with)) {
        all.unreadable("$with");
      }
    }

    private void selected(
        Object entry,
        Capture capture,
        Capture all,
        FilterVisitor<Void> visitor,
        Set<Object> expressions) {
      Map<String, Object> object = Values.object(entry);
      if (object != null && object.containsKey("$field") && object.containsKey("$expr")) {
        all.unreadable("$select");
      } else if (entry instanceof String field) {
        capture.add(field, "$select");
      } else if (Aggregates.isBucketExpr(entry)) {
        capture.add((String) object.get("$field"), "$bucket");
      } else if (Aggregates.isAggregateExpr(entry) || Aggregates.isAggregateOfExpr(entry)) {
        String fn = (String) object.get("$fn");
        if (object.containsKey("$field")) {
          Aggregates.fields(object.get("$field")).forEach(f -> capture.add((String) f, fn));
        } else {
          expressions.add(object.get("$as"));
          Arith.names(object.get("$expr")).forEach(name -> capture.add(name, fn));
        }
        Object where = Values.get(object, "$where");
        if (Values.defined(where)) {
          if (Filters.shapeProblem(where) != null) {
            all.unreadable("$where");
          } else {
            walk(where, visitor, "$where", all);
          }
        }
      } else if (Aggregates.isSelectArithExpr(entry)) {
        expressions.add(object.get("$as"));
      } else {
        all.unreadable("$select");
      }
    }

    /** A predicate has no place in {@code $having}: its field is reported, to be refused. */
    private static FilterVisitor<Void> havingVisitor(Capture capture, Capture source) {
      return new Leaves() {
        @Override
        public Void comparison(String field, String op, Object value) {
          source.add(field, "$having");
          return null;
        }

        @Override
        public Void relation(String field, String op, Map<String, Object> operand) {
          capture.add(field, "$having");
          return null;
        }
      };
    }

    /** Both orders are reported as {@code $order}: a check of the sortable fields covers them. */
    private static void order(
        Map<String, Object> controls, String name, Capture capture, Capture all) {
      Object order = Values.get(controls, name);
      if (Filters.isPlainObject(order)) {
        Values.keys(order).forEach(field -> capture.add(field, "$order"));
      } else if (Values.defined(order)) {
        all.unreadable(name);
      }
    }

    private void related(Object relation, Capture capture, Capture all) {
      if (relation instanceof String name) {
        capture.add(name, "$with");
        return;
      }
      Map<String, Object> entry = Values.object(relation);
      if (entry == null || !(entry.get("name") instanceof String name)) {
        all.unreadable("$with");
        return;
      }
      capture.add(name, "$with");
      Insights nested;
      if (entry.get("insights") instanceof Insights known) {
        nested = known;
      } else if (depth >= MAX_DEPTH) {
        all.unreadable("$with");
        return;
      } else {
        depth++;
        nested = collect(entry.get("filter"), entry.get("controls"), false);
        depth--;
        store(entry, nested);
      }
      prefixed(name, nested, capture);
    }

    private static void store(Map<String, Object> entry, Insights nested) {
      if (!nested.isEmpty()) {
        try {
          entry.put("insights", nested);
        } catch (UnsupportedOperationException e) {
          // (an immutable entry: they are computed again when needed)
        }
      }
    }

    private static void prefixed(String prefix, Insights nested, Capture capture) {
      nested.fields.forEach(
          (field, ops) -> {
            String path = prefix + "." + field;
            ops.forEach(op -> capture.add(path, op));
          });
    }

    private static void aliases(Object select, Set<String> out) {
      for (Object entry : Values.list(select)) {
        if (Aggregates.isComputed(entry)
            && Aggregates.alias(Values.object(entry)) instanceof String alias
            && !alias.isEmpty()) {
          out.add(alias);
        }
      }
    }
  }

  /** A visitor of the leaves of a filter. */
  private abstract static class Leaves implements FilterVisitor<Void> {
    @Override
    public final Void and(List<Void> children) {
      return null;
    }

    @Override
    public final Void or(List<Void> children) {
      return null;
    }

    @Override
    public final Void not(Void child) {
      return null;
    }
  }
}
