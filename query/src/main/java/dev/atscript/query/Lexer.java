package dev.atscript.query;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits a filter text into tokens. Scanned by hand: java.util.regex recurses on the repeated
 * alternations of this grammar and overflows the stack on a long value.
 */
final class Lexer {
  record Token(TokenType type, String value, int pos) {}

  private final String in;
  private final int length;

  /** The run of unquoted text scanned last: its end and its last white space or plus. */
  private int runEnd;

  private int runSpace;

  private Lexer(String in) {
    this.in = in;
    this.length = in.length();
  }

  static List<Token> lex(String input) {
    Lexer lexer = new Lexer(input);
    List<Token> out = new ArrayList<>();
    int at = 0;
    while (at < lexer.length) {
      if (JsValues.isSpace(input.charAt(at))) {
        at++;
        continue;
      }
      Token token = lexer.next(at);
      if (token == null) {
        throw new QuerySyntaxException(
            "Unexpected char '" + input.charAt(at) + "' at " + at + " --- " + input);
      }
      out.add(token);
      at += token.value.length();
    }
    return out;
  }

  /** The token at {@code at}, or null. The order of the attempts decides ties. */
  private Token next(int at) {
    char c = in.charAt(at);
    char after = at + 1 < length ? in.charAt(at + 1) : 0;
    switch (c) {
      case '!':
        return after == '=' ? token(TokenType.NE, at, at + 2) : token(TokenType.BANG, at, at + 1);
      case '>':
        return after == '=' ? token(TokenType.GTE, at, at + 2) : token(TokenType.GT, at, at + 1);
      case '<':
        return after == '=' ? token(TokenType.LTE, at, at + 2) : token(TokenType.LT, at, at + 1);
      case '=':
        return token(TokenType.EQ, at, at + 1);
      case '^':
        return token(TokenType.OR, at, at + 1);
      case '&':
        return token(TokenType.AND, at, at + 1);
      case '(':
        return token(TokenType.LPAREN, at, at + 1);
      case ')':
        return token(TokenType.RPAREN, at, at + 1);
      case '{':
        return token(TokenType.LBRACE, at, at + 1);
      case '}':
        return token(TokenType.RBRACE, at, at + 1);
      case ',':
        return token(TokenType.COMMA, at, at + 1);
      case '~':
        if (after == '=') {
          return token(TokenType.REGEX_OP, at, at + 2);
        }
        break;
      case '/':
        int regex = quoted(at, '/');
        if (regex > 0) {
          while (regex < length && "imsux".indexOf(in.charAt(regex)) >= 0) {
            regex++;
          }
          return token(TokenType.REGEX, at, regex);
        }
        break;
      case '\'':
        int string = quoted(at, '\'');
        if (string > 0) {
          return token(TokenType.STRING, at, string);
        }
        break;
      case '$':
        int name = after == '!' ? at + 2 : at + 1;
        int keyword = name;
        while (keyword < length && Values.word(in.charAt(keyword))) {
          keyword++;
        }
        if (keyword > name) {
          return token(TokenType.KEYWORD, at, keyword);
        }
        break;
      default:
        Token literal = literal(at, c);
        if (literal != null) {
          return literal;
        }
    }
    int text = freeText(at);
    if (text > 0) {
      return token(TokenType.STRING, at, text);
    }
    return Values.path(c) ? bareWord(at) : null;
  }

  private Token token(TokenType type, int from, int to) {
    return new Token(type, in.substring(from, to), from);
  }

  /** The end of the literal closed by {@code quote}, or -1. A backslash does not escape a line end. */
  private int quoted(int at, char quote) {
    for (int i = at + 1; i < length; i++) {
      char c = in.charAt(i);
      if (c == quote) {
        return i + 1;
      }
      if (c == '\\' && (++i == length || UrlText.lineEnd(in.charAt(i)))) {
        return -1;
      }
    }
    return -1;
  }

  /** A number, boolean or null that spans its whole bare run: {@code 1.5.3} is a word. */
  private Token literal(int at, char c) {
    if (Values.digit(c) || c == '-') {
      int whole = c == '-' ? at + 1 : at;
      int end = Values.digits(in, whole);
      if (end == whole || (in.charAt(whole) == '0' && end > whole + 1)) {
        return null;
      }
      if (end < length && in.charAt(end) == '.') {
        int fraction = Values.digits(in, end + 1);
        end = fraction > end + 1 ? fraction : end;
      }
      return bareEnd(end) ? token(TokenType.NUMBER, at, end) : null;
    }
    String word = c == 't' ? "true" : c == 'f' ? "false" : c == 'n' ? "null" : null;
    if (word == null || !in.startsWith(word, at) || !bareEnd(at + word.length())) {
      return null;
    }
    return token(c == 'n' ? TokenType.NULL : TokenType.BOOLEAN, at, at + word.length());
  }

  private boolean bareEnd(int at) {
    return at == length || !(Values.path(in.charAt(at)) || in.charAt(at) == '-');
  }

  /**
   * The end of an unquoted text of several words ({@code John Doe}), or -1: the run up to the next
   * delimiter, when it holds white space or a plus. The run is remembered, so a run of many tokens
   * is scanned once.
   */
  private int freeText(int at) {
    if (at >= runEnd) {
      runSpace = -1;
      runEnd = at;
      while (runEnd < length && "&^){}=><!,".indexOf(in.charAt(runEnd)) < 0) {
        char c = in.charAt(runEnd);
        if (c == '+' || JsValues.isSpace(c)) {
          runSpace = runEnd;
        }
        runEnd++;
      }
    }
    return runSpace > at ? runEnd : -1;
  }

  /** A local date-time, a word with hyphens inside (both strings) or a plain word. */
  private Token bareWord(int at) {
    int date = dateTime(at);
    if (date > 0) {
      return token(TokenType.STRING, at, date);
    }
    int end = pathEnd(at);
    boolean hyphens = false;
    while (true) {
      int next = end;
      while (next < length && in.charAt(next) == '-') {
        next++;
      }
      int part = next > end ? pathEnd(next) : next;
      if (part == next) {
        return token(hyphens ? TokenType.STRING : TokenType.WORD, at, end);
      }
      hyphens = true;
      end = part;
    }
  }

  private int pathEnd(int at) {
    while (at < length && Values.path(in.charAt(at))) {
      at++;
    }
    return at;
  }

  /** The end of {@code YYYY-MM-DDTHH:MM[:SS]}, or -1. */
  private int dateTime(int at) {
    int end = shaped(at, "0000-00-00T00:00");
    if (end < 0) {
      return -1;
    }
    int seconds = shaped(end, ":00");
    end = seconds < 0 ? end : seconds;
    return bareEnd(end) && (end == length || in.charAt(end) != ':') ? end : -1;
  }

  private int shaped(int at, String shape) {
    int end = at + shape.length();
    if (end > length) {
      return -1;
    }
    for (int i = 0; i < shape.length(); i++) {
      char c = in.charAt(at + i);
      if (shape.charAt(i) == '0' ? !Values.digit(c) : c != shape.charAt(i)) {
        return -1;
      }
    }
    return end;
  }
}
