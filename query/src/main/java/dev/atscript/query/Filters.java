package dev.atscript.query;

import dev.atscript.Undefined;
import dev.atscript.internal.JsValues;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * Reads filters: {@code {field: value}}, {@code {field: {$op: value}}}, {@code $and}, {@code $or},
 * {@code $not}, and the relational predicates {@code $some} and {@code $none}.
 */
public final class Filters {
  /** The relational predicate operators. */
  public static final List<String> RELATION_OPS = List.of("$some", "$none");

  private Filters() {}

  public static boolean isRelationOp(String op) {
    return op.equals("$some") || op.equals("$none");
  }

  /** Whether a key of a filter is {@code $and}, {@code $or} or {@code $not}. */
  public static boolean isLogicalKey(String key) {
    return key.equals("$and") || key.equals("$or") || key.equals("$not");
  }

  /** Whether a value is an object ({@code {…}}), not a list or a leaf. */
  public static boolean isPlainObject(Object value) {
    return Values.object(value) != null;
  }

  /** Whether a value of a filter is a leaf to compare with: anything but an object or a list. */
  public static boolean isPrimitive(Object value) {
    return !isPlainObject(value) && !(value instanceof List);
  }

  /** Whether a value is a well-formed relational predicate: only relation operators, on objects. */
  public static boolean isRelationPredicate(Object value) {
    Map<String, Object> ops = Values.object(value);
    return ops != null
        && !ops.isEmpty()
        && ops.entrySet().stream()
            .allMatch(op -> isRelationOp(op.getKey()) && isPlainObject(op.getValue()));
  }

  /** Whether a value holds any relation operator, in a malformed or mixed object too. */
  public static boolean hasRelationOp(Object value) {
    Map<String, Object> ops = Values.object(value);
    return ops != null && RELATION_OPS.stream().anyMatch(ops::containsKey);
  }

  /**
   * Walks a filter and combines the visitor's results. The members of an object are combined with
   * and; one member gives its own result, none gives {@code and([])}. A null filter gives null.
   *
   * @throws IllegalArgumentException for an {@code $and} or {@code $or} that is no list
   */
  public static <R> R walkFilter(Map<String, ?> filter, FilterVisitor<R> visitor) {
    return walk(filter, visitor);
  }

  /**
   * A part of a filter being walked: an object ({@code op} null) or a logical operator.
   *
   * @param rest the keys or the children still to walk
   */
  private record Part<R>(String op, Object node, Iterator<?> rest, List<R> results) {
    R result(FilterVisitor<R> visitor) {
      return switch (op == null ? "" : op) {
        case "$and" -> visitor.and(results);
        case "$or" -> visitor.or(results);
        case "$not" -> visitor.not(results.get(0));
        default -> results.size() == 1 ? results.get(0) : visitor.and(results);
      };
    }
  }

  /**
   * As {@link #walkFilter}, of any value. Without recursion: repeated {@code $having} controls nest
   * as deep as the query is long.
   */
  static <R> R walk(Object filter, FilterVisitor<R> visitor) {
    if (!Values.truthy(filter)) {
      return null;
    }
    Deque<Part<R>> parts = new ArrayDeque<>();
    parts.push(object(filter));
    while (true) {
      Part<R> part = parts.peek();
      if (!part.rest.hasNext()) {
        parts.pop();
        R result = part.result(visitor);
        if (parts.isEmpty()) {
          return result;
        }
        parts.peek().results.add(result);
      } else if (part.op != null) {
        Object child = part.rest.next();
        if (Values.truthy(child)) {
          parts.push(object(child));
        } else {
          part.results.add(null);
        }
      } else {
        String key = (String) part.rest.next();
        Object value = Values.member(part.node, key);
        if (!isLogicalKey(key)) {
          field(key, value, visitor, part.results);
        } else if (Values.defined(value)) {
          parts.push(logical(key, value));
        }
      }
    }
  }

  private static <R> Part<R> object(Object node) {
    return new Part<>(null, node, Values.keys(node).iterator(), new ArrayList<>());
  }

  private static <R> Part<R> logical(String key, Object value) {
    Iterator<?> children;
    if (key.equals("$not")) {
      children = Collections.singletonList(value).iterator();
    } else if (value instanceof List<?> list) {
      children = list.iterator();
    } else {
      throw new IllegalArgumentException(key + " must be a list of filter objects");
    }
    return new Part<>(key, value, children, new ArrayList<>());
  }

  private static <R> void field(
      String field, Object value, FilterVisitor<R> visitor, List<R> results) {
    if (isPrimitive(value)) {
      results.add(visitor.comparison(field, "$eq", value));
      return;
    }
    for (String op : Values.keys(value)) {
      Object operand = Values.member(value, op);
      // (a malformed operand of a relation reaches the visitor as null)
      results.add(
          isRelationOp(op)
              ? visitor.relation(field, op, Values.object(operand))
              : visitor.comparison(field, op, operand));
    }
  }

  /** The first problem in the structure of a filter, or null. */
  static String shapeProblem(Object filter) {
    // (a stack that takes null, which is a problem to report)
    List<Object> stack = new ArrayList<>();
    stack.add(filter);
    while (!stack.isEmpty()) {
      Map<String, Object> node = Values.object(stack.remove(stack.size() - 1));
      if (node == null) {
        return "a filter must be an object";
      }
      for (String key : JsValues.keys(node)) {
        Object value = node.get(key);
        if (value == Undefined.INSTANCE) {
          continue;
        }
        if (key.equals("$and") || key.equals("$or")) {
          if (!(value instanceof List<?> list) || !list.stream().allMatch(Filters::isPlainObject)) {
            return key + " must be a list of filter objects";
          }
          stack.addAll(list);
        } else if (key.equals("$not")) {
          if (!isPlainObject(value)) {
            return "$not must be a filter object";
          }
          stack.add(value);
        } else if (value instanceof List) {
          return "\"" + key + "\" must be a value or an operator object, not a list";
        } else if (!isPrimitive(value)) {
          Map<String, Object> ops = Values.object(value);
          for (String op : JsValues.keys(ops)) {
            Object operand = ops.get(op);
            if (!isRelationOp(op) || operand == Undefined.INSTANCE) {
              continue;
            }
            if (!isPlainObject(operand)) {
              return op + " on \"" + key + "\" needs a filter object";
            }
            stack.add(operand);
          }
        }
      }
    }
    return null;
  }

  private record Frame(Map<String, Object> node, Iterator<String> keys) {}

  /**
   * Visits the fields of a well-formed filter in the order {@link #walkFilter} does, at any depth:
   * each comparison, and each relational predicate without its operand.
   */
  static void eachField(
      Object filter, BiConsumer<String, String> comparison, BiConsumer<String, String> relation) {
    Deque<Frame> frames = new ArrayDeque<>();
    enter(frames, filter);
    while (!frames.isEmpty()) {
      Frame frame = frames.peek();
      if (!frame.keys.hasNext()) {
        frames.pop();
        continue;
      }
      String key = frame.keys.next();
      Object value = frame.node.get(key);
      if (key.equals("$not")) {
        enter(frames, value);
      } else if (isLogicalKey(key)) {
        List<?> list = Values.list(value);
        for (int i = list.size() - 1; i >= 0; i--) {
          enter(frames, list.get(i));
        }
      } else if (isPrimitive(value)) {
        comparison.accept(key, "$eq");
      } else {
        Collection<String> ops = Values.keys(value);
        ops.forEach(op -> (isRelationOp(op) ? relation : comparison).accept(key, op));
      }
    }
  }

  private static void enter(Deque<Frame> frames, Object value) {
    Map<String, Object> node = Values.object(value);
    if (node != null) {
      frames.push(new Frame(node, JsValues.keys(node).iterator()));
    }
  }
}
