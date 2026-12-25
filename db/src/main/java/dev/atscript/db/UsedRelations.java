package dev.atscript.db;

import dev.atscript.query.Filters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The relations a query names, in what it loads and in its filters: by name, each with its own. */
final class UsedRelations {
  private final Map<String, UsedRelations> of = new LinkedHashMap<>();

  private UsedRelations at(String name) {
    return of.computeIfAbsent(name, missing -> new UsedRelations());
  }

  void with(List<With> entries) {
    for (With entry : entries) {
      UsedRelations inside = at(entry.name());
      inside.with(entry.with());
      inside.filter(entry.filter());
    }
  }

  void filter(Map<String, Object> filter) {
    if (filter == null) {
      return;
    }
    filter.forEach(
        (key, value) -> {
          if (value instanceof List<?> parts && (key.equals("$and") || key.equals("$or"))) {
            parts.stream()
                .filter(Map.class::isInstance)
                .forEach(part -> filter(Values.object(part)));
          } else if (value instanceof Map<?, ?> part && key.equals("$not")) {
            filter(Values.object(part));
          } else if (value instanceof Map<?, ?> ops && !key.startsWith("$")) {
            for (String op : Filters.RELATION_OPS) {
              if (ops.get(op) instanceof Map<?, ?> operand) {
                at(key).filter(Values.object(operand));
              }
            }
          }
        });
  }

  private void named(String around, ReadRules rules) {
    of.forEach(
        (name, inside) -> {
          rules.uses(around + name);
          inside.named(around + name + ".", rules);
        });
  }

  /** Those of related rows only where there is such a relation for this request. */
  void tell(AtTable table, ReadRules rules) {
    named("", rules);
    of.forEach(
        (name, inside) -> {
          AtTable.Relation relation = table.relationNamed(name);
          if (!inside.of.isEmpty() && relation != null && table.visible(name, rules)) {
            inside.tell(table.related(relation), rules.related(name));
          }
        });
  }
}
