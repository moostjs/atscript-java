package dev.atscript.query;

import dev.atscript.internal.JsValues;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Arithmetic expressions of a {@code $select}: a number, a name, or {@code {$op, $args}} with the
 * operators {@code + - * /} and {@code coalesce}.
 */
public final class Arith {
  /** Most numbers, names and operators an expression may have. */
  public static final int MAX_NODES = 64;

  /** Deepest nesting an expression may have; a number or a name is 1 deep. */
  public static final int MAX_DEPTH = 16;

  /** Parentheses and unary minuses the parser follows. */
  private static final int MAX_PARSE_NESTING = 64;

  private static final int MAX_FORMAT_DEPTH = 1000;

  private static final Object[] NO_ARGS = {};

  private Arith() {}

  // ── Parsing ───────────────────────────────────────────────────────────────

  /**
   * Reads an expression text: {@code (price-cost)*qty}, {@code coalesce(a,0)}. Checks the syntax
   * only; {@link #validateArith} checks the limits. A long sum gives a tree as deep as it has
   * terms, so validate before any recursive use.
   *
   * @throws QuerySyntaxException with the offset of the problem
   */
  public static Object parseArith(String text) {
    return new Parser(lex(text)).parse();
  }

  private enum Kind {
    NUMBER,
    NAME,
    OP,
    END
  }

  /** {@code value}: a Number, else the text. */
  private record Token(Kind kind, Object value, int pos) {
    boolean is(String op) {
      return kind == Kind.OP && value.equals(op);
    }
  }

  private static List<Token> lex(String s) {
    List<Token> out = new ArrayList<>();
    int i = 0;
    while (i < s.length()) {
      char c = s.charAt(i);
      int end = i + 1;
      if (JsValues.isSpace(c)) {
        i++;
        continue;
      }
      if ("+-*/(),".indexOf(c) >= 0) {
        out.add(new Token(Kind.OP, String.valueOf(c), i));
      } else if (Values.digit(c)) {
        end = numberEnd(s, i);
        out.add(new Token(Kind.NUMBER, number(s.substring(i, end), i), i));
      } else if (Values.word(c)) {
        while (end < s.length() && Values.path(s.charAt(end))) {
          end++;
        }
        out.add(new Token(Kind.NAME, s.substring(i, end), i));
      } else {
        throw new QuerySyntaxException("Unexpected character \"" + c + "\" at offset " + i);
      }
      i = end;
    }
    out.add(new Token(Kind.END, "", s.length()));
    return out;
  }

  private static int numberEnd(String s, int at) {
    int end = Values.digits(s, at);
    if (end < s.length() && s.charAt(end) == '.') {
      int fraction = Values.digits(s, end + 1);
      end = fraction > end + 1 ? fraction : end;
    }
    if (end < s.length() && (s.charAt(end) == 'e' || s.charAt(end) == 'E')) {
      boolean signed =
          end + 1 < s.length() && (s.charAt(end + 1) == '+' || s.charAt(end + 1) == '-');
      int from = signed ? end + 2 : end + 1;
      int exponent = Values.digits(s, from);
      end = exponent > from ? exponent : end;
    }
    return end;
  }

  private static Number number(String text, int pos) {
    double d = Double.parseDouble(text);
    if (d == 0) {
      for (int i = 0; i < text.length() && text.charAt(i) != 'e' && text.charAt(i) != 'E'; i++) {
        if (text.charAt(i) >= '1' && text.charAt(i) <= '9') {
          throw new QuerySyntaxException(
              "Number \"" + text + "\" underflows to 0 at offset " + pos);
        }
      }
    }
    return Values.number(d);
  }

  private static final class Parser {
    private final List<Token> tokens;
    private int at;
    private int nesting;

    Parser(List<Token> tokens) {
      this.tokens = tokens;
    }

    private Token peek() {
      return tokens.get(at);
    }

    private static QuerySyntaxException error(String message, Token token) {
      return new QuerySyntaxException(message + " at offset " + token.pos);
    }

    private void enter() {
      if (++nesting > MAX_PARSE_NESTING) {
        throw error("Expression is nested too deeply", peek());
      }
    }

    Object parse() {
      Object out = sum();
      Token rest = peek();
      if (rest.kind != Kind.END) {
        String what = rest.kind == Kind.OP ? "Unexpected \"" : "Missing operator before \"";
        throw error(what + JsValues.string(rest.value) + "\"", rest);
      }
      return out;
    }

    private Object sum() {
      Object left = product();
      while (peek().is("+") || peek().is("-")) {
        String op = (String) tokens.get(at++).value;
        left = node(op, left, product());
      }
      return left;
    }

    private Object product() {
      Object left = unary();
      while (peek().is("*") || peek().is("/")) {
        String op = (String) tokens.get(at++).value;
        left = node(op, left, unary());
      }
      return left;
    }

    private Object unary() {
      if (!peek().is("-")) {
        return primary();
      }
      at++;
      Token next = peek();
      if (next.kind == Kind.NUMBER) {
        at++;
        return Values.number(-((Number) next.value).doubleValue());
      }
      enter();
      Object arg = unary();
      nesting--;
      return node("-", arg);
    }

    private Object primary() {
      Token token = peek();
      if (token.kind == Kind.NUMBER) {
        at++;
        return token.value;
      }
      if (token.kind == Kind.NAME) {
        at++;
        return peek().is("(") ? coalesce(token) : token.value;
      }
      if (token.is("(")) {
        at++;
        enter();
        Object inner = sum();
        close();
        return inner;
      }
      throw error(
          token.kind == Kind.END
              ? "Unexpected end of expression"
              : "Unexpected \"" + token.value + "\"",
          token);
    }

    private Object coalesce(Token name) {
      if (!name.value.equals("coalesce")) {
        throw error("Unknown function \"" + name.value + "\"", name);
      }
      at++;
      enter();
      List<Object> args = new ArrayList<>();
      args.add(sum());
      while (peek().is(",")) {
        at++;
        args.add(sum());
      }
      close();
      if (args.size() < 2) {
        throw error("coalesce needs at least 2 arguments", name);
      }
      return node("coalesce", args.toArray());
    }

    private void close() {
      if (!peek().is(")")) {
        throw error("Expected \")\"", peek());
      }
      at++;
      nesting--;
    }
  }

  // ── Building ──────────────────────────────────────────────────────────────

  private static Map<String, Object> node(String op, Object... args) {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("$op", op);
    out.put("$args", new ArrayList<>(Arrays.asList(args)));
    return out;
  }

  /**
   * {@code a + b + …}, folded from the left as {@link #parseArith} does. One term is returned as it
   * is.
   *
   * @throws IllegalArgumentException without terms, or when the result is nested too deeply
   */
  public static Object arithAdd(Object... terms) {
    return fold("+", "arithAdd", terms);
  }

  /** {@code a * b * …}, as {@link #arithAdd}. */
  public static Object arithMul(Object... terms) {
    return fold("*", "arithMul", terms);
  }

  private static Object fold(String op, String fn, Object[] terms) {
    if (terms.length == 0) {
      throw new IllegalArgumentException(fn + " needs at least 1 term");
    }
    int below = terms.length > 1 ? 1 : 0;
    int depth = 0;
    for (int i = 0; i < terms.length; i++) {
      int own = depth(terms[i]);
      if (own + below > MAX_DEPTH) {
        throw new IllegalArgumentException(
            fn + " term " + i + " is nested " + (own > MAX_DEPTH ? "over " + MAX_DEPTH : own)
                + " levels deep, which no longer fits in ARITH_MAX_DEPTH (" + MAX_DEPTH
                + ") once it is a term: simplify or split that term");
      }
      depth = i == 0 ? own : Math.max(depth, own) + 1;
    }
    if (depth > MAX_DEPTH) {
      throw new IllegalArgumentException(
          fn + " over " + terms.length + " terms nests deeper than " + MAX_DEPTH
              + " levels (ARITH_MAX_DEPTH): group the terms, e.g. " + fn + "(" + fn + "(a, b), "
              + fn + "(c, d))");
    }
    Object out = terms[0];
    for (int i = 1; i < terms.length; i++) {
      out = node(op, out, terms[i]);
    }
    return out;
  }

  private record Level(Object expr, int depth) {}

  /** The depth of an expression, counted up to one past the limit. */
  private static int depth(Object expr) {
    int max = 0;
    Deque<Level> stack = new ArrayDeque<>();
    stack.push(new Level(expr, 1));
    while (!stack.isEmpty() && max <= MAX_DEPTH) {
      Level level = stack.pop();
      max = Math.max(max, level.depth);
      for (Object arg : args(level.expr)) {
        stack.push(new Level(arg, level.depth + 1));
      }
    }
    return max;
  }

  // ── Checking ──────────────────────────────────────────────────────────────

  /** The operator of a node, or null for anything that is no {@code {$op, $args}}. */
  private static String op(Object expr) {
    Map<String, Object> node = Values.object(expr);
    return node != null && node.get("$op") instanceof String op && node.get("$args") instanceof List
        ? op
        : null;
  }

  /** The arguments of a node; none for anything else. */
  private static Object[] args(Object expr) {
    return op(expr) == null ? NO_ARGS : ((List<?>) Values.object(expr).get("$args")).toArray();
  }

  /** The problem with one node, not its children, or null. */
  private static String problem(Object expr) {
    if (expr instanceof Number n) {
      double d = n.doubleValue();
      return Double.isFinite(d)
          ? null
          : "Expression literal " + JsValues.number(d) + " is not finite";
    }
    if (expr instanceof String name) {
      return Values.isName(name) ? null : "Invalid name \"" + name + "\" in expression";
    }
    String op = op(expr);
    if (op == null) {
      return "Invalid expression: expected a number, a name or an { $op, $args } node";
    }
    int count = args(expr).length;
    return switch (op) {
      case "coalesce" -> count < 2 ? "coalesce needs at least 2 arguments" : null;
      case "-" -> count != 1 && count != 2 ? "Operator \"-\" takes 1 or 2 arguments" : null;
      case "+", "*", "/" -> count != 2 ? "Operator \"" + op + "\" takes 2 arguments" : null;
      default -> "Unknown operator \"" + op + "\" — use + - * / or coalesce";
    };
  }

  /**
   * The problems of an expression, as {@code {path: "$select", message}}: unknown operators, wrong
   * numbers of arguments, invalid names, numbers that are not finite or not safe integers, no name
   * at all, and more than {@link #MAX_NODES} nodes or {@link #MAX_DEPTH} levels.
   */
  public static List<Map<String, Object>> validateArith(Object expr) {
    Check check = new Check();
    check.visit(expr, 1);
    if (check.tooMany) {
      check.add("Expression is too large (more than " + MAX_NODES + " nodes)");
    }
    if (check.tooDeep) {
      check.add("Expression is nested too deeply (more than " + MAX_DEPTH + " levels)");
    }
    if (check.issues.isEmpty() && check.names == 0) {
      check.add("Expression has no field or alias — a constant is not allowed");
    }
    return check.issues;
  }

  /** Stops at a limit, so the work on a hostile expression is bounded. */
  private static final class Check {
    final List<Map<String, Object>> issues = new ArrayList<>();
    int nodes;
    int names;
    boolean tooMany;
    boolean tooDeep;

    void add(String message) {
      issues.add(Aggregates.issue("$select", message, null));
    }

    void visit(Object expr, int depth) {
      if (++nodes > MAX_NODES) {
        tooMany = true;
        return;
      }
      if (depth > MAX_DEPTH) {
        tooDeep = true;
        return;
      }
      String problem = problem(expr);
      if (problem != null) {
        add(problem);
      }
      if (expr instanceof Number n) {
        double d = n.doubleValue();
        if (Double.isFinite(d) && Math.abs(d) > Values.MAX_SAFE_INTEGER) {
          add("Expression literal " + JsValues.number(d) + " exceeds the safe integer range");
        }
        return;
      }
      if (expr instanceof String) {
        names++;
        return;
      }
      String op = op(expr);
      if (op == null || !List.of("+", "-", "*", "/", "coalesce").contains(op)) {
        return;
      }
      for (Object arg : args(expr)) {
        if (tooMany || tooDeep) {
          break;
        }
        visit(arg, depth + 1);
      }
    }
  }

  // ── Reading ───────────────────────────────────────────────────────────────

  /** The distinct names of an expression, in the order of first use. */
  public static List<String> arithNames(Object expr) {
    return new ArrayList<>(names(expr));
  }

  static Set<String> names(Object expr) {
    Set<String> out = new LinkedHashSet<>();
    // (without recursion: the expression may not be validated yet)
    List<Object> stack = new ArrayList<>();
    stack.add(expr);
    while (!stack.isEmpty()) {
      Object e = stack.remove(stack.size() - 1);
      if (e instanceof String name) {
        out.add(name);
      }
      Object[] args = args(e);
      for (int i = args.length - 1; i >= 0; i--) {
        stack.add(args[i]);
      }
    }
    return out;
  }

  /**
   * Whether an expression may be NULL: a division (by zero), a name that may be, or a {@code
   * coalesce} of nothing but such. For a validated expression.
   */
  public static boolean arithNullable(Object expr, Predicate<String> isNullable) {
    if (expr instanceof Number) {
      return false;
    }
    if (expr instanceof String name) {
      return isNullable.test(name);
    }
    String problem = problem(expr);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    String op = op(expr);
    if (op.equals("/")) {
      return true;
    }
    boolean every = op.equals("coalesce");
    for (Object arg : args(expr)) {
      if (arithNullable(arg, isNullable) != every) {
        return !every;
      }
    }
    return every;
  }

  // ── Printing ──────────────────────────────────────────────────────────────

  /**
   * The text of an expression, with no more parentheses than needed: the inverse of {@link
   * #parseArith}.
   *
   * @throws IllegalArgumentException for a malformed expression
   */
  public static String formatArith(Object expr) {
    return formatArith(expr, false);
  }

  /** As {@link #formatArith(Object)}; {@code encodePlus} writes {@code +} as {@code %2B}, for a URL. */
  public static String formatArith(Object expr, boolean encodePlus) {
    StringBuilder out = new StringBuilder();
    format(expr, 0, false, 0, encodePlus ? "%2B" : "+", out);
    return out.toString();
  }

  private static void format(
      Object expr, int parent, boolean right, int depth, String plus, StringBuilder out) {
    if (depth > MAX_FORMAT_DEPTH) {
      throw new IllegalArgumentException("Expression is nested too deeply to format");
    }
    String problem = problem(expr);
    if (problem != null) {
      throw new IllegalArgumentException(problem);
    }
    if (expr instanceof Number n) {
      out.append(literal(n));
      return;
    }
    if (expr instanceof String) {
      out.append(expr);
      return;
    }
    String op = op(expr);
    Object[] args = args(expr);
    if (op.equals("coalesce")) {
      out.append("coalesce(");
      for (int i = 0; i < args.length; i++) {
        out.append(i > 0 ? "," : "");
        format(args[i], 0, false, depth + 1, plus, out);
      }
      out.append(')');
    } else if (args.length == 1) {
      out.append('-');
      if (args[0] instanceof Number n) {
        out.append('(').append(literal(n)).append(')');
      } else {
        format(args[0], 3, false, depth + 1, plus, out);
      }
    } else {
      int own = op.equals("+") || op.equals("-") ? 1 : 2;
      boolean wrapped = own < parent || (own == parent && right);
      out.append(wrapped ? "(" : "");
      format(args[0], own, false, depth + 1, plus, out);
      out.append(op.equals("+") ? plus : op);
      format(args[1], own, true, depth + 1, plus, out);
      out.append(wrapped ? ")" : "");
    }
  }

  /** (without the plus of {@code 1e+21}, which a URL would have to escape) */
  private static String literal(Number n) {
    return JsValues.number(n.doubleValue()).replace("e+", "e");
  }
}
