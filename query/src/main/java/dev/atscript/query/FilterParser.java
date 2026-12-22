package dev.atscript.query;

import dev.atscript.query.Lexer.Token;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Reads a filter text ({@code age>=18&(status=a^status=b)}) into a filter object. */
final class FilterParser {
  /** The two limits bound the recursion here and in everything that walks the filter. */
  private static final int MAX_RELATION_DEPTH = 32;

  private static final int MAX_GROUP_DEPTH = 100;

  private final List<Token> tokens;
  private int at;
  private int relations;
  private int groups;

  private FilterParser(List<Token> tokens) {
    this.tokens = tokens;
  }

  static Map<String, Object> parse(String text) {
    FilterParser parser = new FilterParser(Lexer.lex(text));
    Map<String, Object> out = parser.disjunction();
    if (parser.at < parser.tokens.size()) {
      throw new QuerySyntaxException(
          "Unexpected token at pos " + parser.peek(0).pos() + ". End of input expected.");
    }
    return out;
  }

  private Token peek(int offset) {
    int i = at + offset;
    return i < tokens.size() ? tokens.get(i) : null;
  }

  private boolean next(int offset, TokenType type) {
    Token token = peek(offset);
    return token != null && token.type() == type;
  }

  private Token take() {
    return take(null);
  }

  private Token take(TokenType type) {
    Token token = peek(0);
    if (token == null) {
      throw new QuerySyntaxException(
          "Expected " + (type == null ? "a token" : type.text) + ", got end of input");
    }
    if (type != null && token.type() != type) {
      throw new QuerySyntaxException(
          "Expected " + type.text + ", got \"" + token.value() + "\" at pos " + token.pos());
    }
    at++;
    return token;
  }

  private String field() {
    return checkFieldName(take(TokenType.WORD).value());
  }

  /**
   * Refuses the one name JavaScript cannot set on an object, so that a query means the same in every
   * runtime.
   */
  static String checkFieldName(String name) {
    if (name.equals("__proto__")) {
      throw new QuerySyntaxException("\"__proto__\" is not a field name");
    }
    return name;
  }

  private boolean match(TokenType type) {
    if (next(0, type)) {
      at++;
      return true;
    }
    return false;
  }

  private Map<String, Object> disjunction() {
    Map<String, Object> first = conjunction();
    if (!next(0, TokenType.OR)) {
      return first;
    }
    List<Object> nodes = new ArrayList<>();
    nodes.add(first);
    while (match(TokenType.OR)) {
      nodes.add(conjunction());
    }
    return Values.entry("$or", nodes);
  }

  private Map<String, Object> conjunction() {
    Map<String, Object> first = term();
    if (!next(0, TokenType.AND)) {
      return first;
    }
    List<Map<String, Object>> nodes = new ArrayList<>();
    nodes.add(first);
    while (match(TokenType.AND)) {
      nodes.add(term());
    }
    return merge(nodes);
  }

  private Map<String, Object> term() {
    Token token = peek(0);
    if (token == null) {
      Token last = tokens.isEmpty() ? null : tokens.get(tokens.size() - 1);
      throw new QuerySyntaxException(
          "Unexpected end of input"
              + (last == null ? "" : " after \"" + last.value() + "\" at pos " + last.pos()));
    }
    if (token.type() == TokenType.BANG && next(1, TokenType.LPAREN)) {
      at++;
      return Values.entry("$not", group());
    }
    if (token.type() == TokenType.LPAREN) {
      return group();
    }
    if (token.type() == TokenType.NUMBER || token.type() == TokenType.STRING) {
      Map<String, Object> between = between();
      if (between != null) {
        return between;
      }
    }
    if (token.value().equals("$exists") || token.value().equals("$!exists")) {
      return exists();
    }
    if ((token.type() == TokenType.WORD && next(1, TokenType.LBRACE))
        || (next(1, TokenType.BANG) && next(2, TokenType.LBRACE))) {
      return inList();
    }
    String field = field();
    Token op = take();
    Token relation = peek(0);
    if (relation != null
        && relation.type() == TokenType.KEYWORD
        && Filters.isRelationOp(relation.value())) {
      return relation(field, op, relation);
    }
    Object literal = literal();
    if (op.type() == TokenType.EQ) {
      return Values.entry(field, literal);
    }
    String name =
        switch (op.type()) {
          case NE -> "$ne";
          case GT -> "$gt";
          case GTE -> "$gte";
          case LT -> "$lt";
          case LTE -> "$lte";
          case REGEX_OP -> "$regex";
          default ->
              throw new QuerySyntaxException(
                  "Unsupported operator \"" + op.value() + "\" at pos " + op.pos());
        };
    return Values.entry(field, Values.entry(name, literal));
  }

  private Map<String, Object> group() {
    Token open = take(TokenType.LPAREN);
    if (++groups > MAX_GROUP_DEPTH) {
      throw new QuerySyntaxException(
          "Groups nested deeper than " + MAX_GROUP_DEPTH + " levels at pos " + open.pos());
    }
    Map<String, Object> inside = disjunction();
    groups--;
    take(TokenType.RPAREN);
    return inside;
  }

  /** {@code 18<=age<65}; null, with nothing read, when no {@code <} follows the literal. */
  private Map<String, Object> between() {
    int start = at;
    Object low = literal();
    TokenType first = take().type();
    if (first != TokenType.LT && first != TokenType.LTE) {
      at = start;
      return null;
    }
    String field = field();
    Token second = take();
    if (second.type() != TokenType.LT && second.type() != TokenType.LTE) {
      throw new QuerySyntaxException("Invalid between syntax at pos " + second.pos());
    }
    Map<String, Object> ops = Values.entry(first == TokenType.LT ? "$gt" : "$gte", low);
    ops.put(second.type() == TokenType.LT ? "$lt" : "$lte", literal());
    return Values.entry(field, ops);
  }

  private Map<String, Object> exists() {
    boolean positive = take(TokenType.KEYWORD).value().equals("$exists");
    take(TokenType.EQ);
    Map<String, Object> out = new LinkedHashMap<>();
    do {
      out.put(field(), Values.entry("$exists", positive));
    } while (match(TokenType.COMMA));
    return out;
  }

  private Map<String, Object> inList() {
    String field = field();
    boolean negated = match(TokenType.BANG);
    take(TokenType.LBRACE);
    List<Object> items = new ArrayList<>();
    if (!next(0, TokenType.RBRACE)) {
      do {
        items.add(literal());
      } while (match(TokenType.COMMA));
    }
    take(TokenType.RBRACE);
    return Values.entry(field, Values.entry(negated ? "$nin" : "$in", items));
  }

  /** {@code field=$some(…)} and {@code field=$none(…)}. */
  private Map<String, Object> relation(String field, Token op, Token relation) {
    if (op.type() != TokenType.EQ) {
      throw new QuerySyntaxException(
          "Relational predicate \"" + relation.value() + "\" must follow \"=\" (got \""
              + op.value() + "\" at pos " + op.pos() + "); negate with " + field
              + "=$none(…) or !(…)");
    }
    if (relations >= MAX_RELATION_DEPTH) {
      throw new QuerySyntaxException(
          "Relational predicates nested deeper than " + MAX_RELATION_DEPTH + " levels at pos "
              + relation.pos());
    }
    at++;
    take(TokenType.LPAREN);
    relations++;
    Map<String, Object> operand =
        next(0, TokenType.RPAREN) ? new LinkedHashMap<>() : disjunction();
    relations--;
    take(TokenType.RPAREN);
    return Values.entry(field, Values.entry(relation.value(), operand));
  }

  private Object literal() {
    Token token = take();
    return switch (token.type()) {
      case NUMBER -> Values.literal(token.value());
      case BOOLEAN -> token.value().equals("true");
      case NULL -> null;
      case REGEX, WORD -> token.value();
      case STRING -> UrlText.unescape(token.value());
      default ->
          throw new QuerySyntaxException(
              "Unexpected literal \"" + token.value() + "\" at pos " + token.pos());
    };
  }

  /**
   * The nodes as one object where their fields and operators do not clash, else as an {@code $and}.
   * A relational predicate never shares an operator map with comparisons: such a map is neither.
   */
  private static Map<String, Object> merge(List<Map<String, Object>> nodes) {
    List<Object> merged = new ArrayList<>();
    Map<String, Object> current = new LinkedHashMap<>();
    for (Map<String, Object> node : nodes) {
      if (node.keySet().stream().anyMatch(Filters::isLogicalKey)) {
        merged.add(node);
        continue;
      }
      for (Map.Entry<String, Object> clause : node.entrySet()) {
        String field = clause.getKey();
        Object value = clause.getValue();
        if (!current.containsKey(field)) {
          current.put(field, value);
          continue;
        }
        Object known = current.get(field);
        Collection<String> knownOps = ops(known);
        Collection<String> ops = ops(value);
        if (knownOps.stream().anyMatch(ops::contains)
            || knownOps.stream().anyMatch(Filters::isRelationOp)
                != ops.stream().anyMatch(Filters::isRelationOp)) {
          merged.add(current);
          current = Values.entry(field, value);
        } else {
          Map<String, Object> both = new LinkedHashMap<>();
          knownOps.forEach(op -> both.put(op, operand(known, op)));
          ops.forEach(op -> both.put(op, operand(value, op)));
          current.put(field, both);
        }
      }
    }
    if (!current.isEmpty()) {
      merged.add(current);
    }
    if (merged.size() == 1) {
      @SuppressWarnings("unchecked")
      Map<String, Object> only = (Map<String, Object>) merged.get(0);
      return only;
    }
    return Values.entry("$and", merged);
  }

  private static Collection<String> ops(Object value) {
    return value instanceof Map<?, ?> map
        ? new LinkedHashSet<>(Values.object(map).keySet())
        : List.of("$eq");
  }

  private static Object operand(Object value, String op) {
    return value instanceof Map<?, ?> map ? map.get(op) : value;
  }
}
