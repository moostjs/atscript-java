package dev.atscript.internal;

import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * A JavaScript regular expression, tested as {@code RegExp.test} does. The two dialects read many
 * patterns differently ({@code $}, {@code .}, {@code \s}, {@code \b}, brackets in classes), so the
 * pattern is translated once.
 *
 * <p>Refused, with an error naming the pattern: the {@code v} flag. Not a public API.
 */
public final class JsRegex {
  private static final ConcurrentHashMap<String, JsRegex> CACHE = new ConcurrentHashMap<>();

  private static final String SPACE =
      "\\t-\\r \\xA0\\u1680\\u2000-\\u200A\\u2028\\u2029\\u202F\\u205F\\u3000\\uFEFF";
  private static final String NOT_SPACE =
      "\\x00-\\x08\\x0E-\\x1F!-\\x9F\\xA1-\\u167F\\u1681-\\u1FFF\\u200B-\\u2027\\u202A-\\u202E"
          + "\\u2030-\\u205E\\u2060-\\u2FFF\\u3001-\\uFEFE\\uFF00-\\x{10FFFF}";
  private static final String LINE_ENDS = "\\n\\r\\u2028\\u2029";

  /** Where surrogates go when a pattern without the {@code u} flag reads UTF-16 units. */
  private static final int UNITS = 0xE000 - 0xD800;

  private final Pattern pattern;
  private final boolean units;

  private JsRegex(Pattern pattern, boolean units) {
    this.pattern = pattern;
    this.units = units;
  }

  /** The compiled pattern of a model, kept for good. */
  public static JsRegex of(String source, String flags) {
    String key = (flags == null ? "" : flags) + "/" + source;
    JsRegex known = CACHE.get(key);
    if (known == null) {
      known = compile(source, flags == null ? "" : flags);
      CACHE.put(key, known);
    }
    return known;
  }

  public boolean test(String value) {
    return pattern.matcher(units ? units(value) : value).find();
  }

  /**
   * Java always reads a surrogate pair as one character; JavaScript without the {@code u} flag as
   * two. Both halves are moved to private-use characters, in the value and in the pattern.
   */
  private static String units(String s) {
    for (int i = 0; i < s.length(); i++) {
      if (Character.isSurrogate(s.charAt(i))) {
        char[] out = s.toCharArray();
        for (; i < out.length; i++) {
          out[i] = Character.isSurrogate(out[i]) ? (char) (out[i] + UNITS) : out[i];
        }
        return new String(out);
      }
    }
    return s;
  }

  /**
   * A pattern that is not kept, as one of a request.
   *
   * @throws IllegalArgumentException when it is no pattern
   */
  public static JsRegex compile(String source, String flags) {
    if (flags.indexOf('v') >= 0) {
      throw new IllegalArgumentException(
          "Regular expression /" + source + "/" + flags + ": the v flag is not supported");
    }
    boolean unicode = flags.indexOf('u') >= 0;
    Translator translator =
        new Translator(source, unicode, flags.indexOf('m') >= 0, flags.indexOf('s') >= 0);
    String java = translator.translate();
    if (flags.indexOf('y') >= 0) {
      java = "\\A(?:" + java + ")";
    }
    int options = 0;
    if (flags.indexOf('i') >= 0) {
      // (without u, no ASCII letter matches a non-ASCII one, as K does the Kelvin sign)
      options = Pattern.CASE_INSENSITIVE;
      if (unicode || translator.wide) {
        options |= Pattern.UNICODE_CASE;
      }
    }
    try {
      return new JsRegex(Pattern.compile(java, options), !unicode);
    } catch (PatternSyntaxException e) {
      throw new IllegalArgumentException(
          "Regular expression /" + source + "/" + flags + " cannot be used in Java: "
              + e.getDescription(),
          e);
    }
  }

  private static final class Translator {
    private final String in;
    private final boolean unicode;
    private final boolean multiline;
    private final boolean dotAll;
    private final StringBuilder out = new StringBuilder();
    private int at;

    /** The pattern names a character outside ASCII. */
    boolean wide;

    Translator(String in, boolean unicode, boolean multiline, boolean dotAll) {
      this.in = in;
      this.unicode = unicode;
      this.multiline = multiline;
      this.dotAll = dotAll;
    }

    String translate() {
      while (at < in.length()) {
        char c = in.charAt(at);
        switch (c) {
          case '^' -> {
            at++;
            out.append(multiline ? "(?<![^" + LINE_ENDS + "])" : "\\A");
          }
          case '$' -> {
            at++;
            out.append(multiline ? "(?![^" + LINE_ENDS + "])" : "\\z");
          }
          case '.' -> {
            at++;
            out.append(dotAll ? "[\\x00-\\x{10FFFF}]" : "[^" + LINE_ENDS + "]");
          }
          case '[' -> charClass();
          case '\\' -> escape();
          case '{' -> {
            int end = quantifier();
            if (end > 0) {
              out.append(in, at, end);
              at = end;
            } else {
              at++;
              out.append("\\{");
            }
          }
          case '(' -> group();
          case ')', '|', '*', '+', '?' -> {
            at++;
            out.append(c);
          }
          default -> literal(codePoint());
        }
      }
      return out.toString();
    }

    /** The end of the quantifier {@code {n}}, {@code {n,}} or {@code {n,m}} here, or -1. */
    private int quantifier() {
      int i = at + 1;
      int digits = i;
      while (i < in.length() && Character.digit(in.charAt(i), 10) >= 0) {
        i++;
      }
      if (i == digits) {
        return -1;
      }
      if (i < in.length() && in.charAt(i) == ',') {
        i++;
        while (i < in.length() && Character.digit(in.charAt(i), 10) >= 0) {
          i++;
        }
      }
      return i < in.length() && in.charAt(i) == '}' ? i + 1 : -1;
    }

    private void group() {
      at++;
      out.append('(');
      if (in.startsWith("?<", at) && !in.startsWith("?<=", at) && !in.startsWith("?<!", at)) {
        int end = in.indexOf('>', at);
        out.append("?<").append(groupName(in.substring(at + 2, end))).append('>');
        at = end + 1;
      } else if (at < in.length() && in.charAt(at) == '?') {
        // (?: (?= (?! (?<= (?<! read alike)
        out.append('?');
        at++;
        while (at < in.length() && "<=!:".indexOf(in.charAt(at)) >= 0) {
          char c = in.charAt(at++);
          out.append(c);
          if (c != '<') {
            break;
          }
        }
      }
    }

    /** Java group names are ASCII letters and digits only. */
    private static String groupName(String name) {
      StringBuilder out = new StringBuilder("g");
      for (int i = 0; i < name.length(); i++) {
        char c = name.charAt(i);
        boolean plain = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Y') || (c >= '0' && c <= '9');
        out.append(plain ? String.valueOf(c) : "Z" + (int) c + "Z");
      }
      return out.toString();
    }

    private int codePoint() {
      int c = unicode ? in.codePointAt(at) : in.charAt(at);
      at += Character.charCount(c);
      return c;
    }

    /** One character that means itself, in a class or out of one. */
    private void literal(int c) {
      if (c > 127) {
        wide = true;
      }
      if (!unicode && c >= 0xD800 && c <= 0xDFFF) {
        c += UNITS;
      }
      boolean word = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
      if (word || c == '_' || c == ' ') {
        out.append((char) c);
      } else if (c > 32 && c < 127) {
        out.append('\\').append((char) c);
      } else {
        out.append("\\x{").append(Integer.toHexString(c)).append('}');
      }
    }

    private void escape() {
      char c = at + 1 < in.length() ? in.charAt(at + 1) : '\\';
      if (c >= '1' && c <= '9') {
        // (a back reference)
        out.append('\\').append(c);
        at += 2;
        return;
      }
      switch (c) {
        case 'b' -> word("(?:(?<=\\w)(?!\\w)|(?<!\\w)(?=\\w))");
        case 'B' -> word("(?:(?<=\\w)(?=\\w)|(?<!\\w)(?!\\w))");
        case 's' -> word("[" + SPACE + "]");
        case 'S' -> word("[^" + SPACE + "]");
        case 'd', 'D', 'w', 'W' -> word("\\" + c);
        case 'k' -> {
          int end = in.indexOf('>', at);
          if (end < 0) {
            literal(escaped());
          } else {
            out.append("\\k<").append(groupName(in.substring(at + 3, end))).append('>');
            at = end + 1;
          }
        }
        case 'p', 'P' -> property(c);
        default -> literal(escaped());
      }
    }

    private void word(String java) {
      at += 2;
      out.append(java);
    }

    private void property(char c) {
      if (!unicode) {
        literal(escaped());
        return;
      }
      int end = in.indexOf('}', at);
      out.append('\\').append(c).append('{');
      String name = in.substring(at + 3, end);
      out.append(name.replaceFirst("^(Script|sc|Script_Extensions|scx)=", "script="));
      out.append('}');
      at = end + 1;
    }

    /** Reads an escape that stands for one character. */
    private int escaped() {
      at++;
      if (at >= in.length()) {
        return '\\';
      }
      int c = codePoint();
      switch (c) {
        case 't':
          return '\t';
        case 'n':
          return '\n';
        case 'v':
          return 0x0B;
        case 'f':
          return '\f';
        case 'r':
          return '\r';
        case '0':
          return 0;
        case 'c':
          return at < in.length() ? in.charAt(at++) % 32 : 'c';
        case 'x':
          return hex(2, 'x');
        case 'u':
          if (unicode && at < in.length() && in.charAt(at) == '{') {
            int end = in.indexOf('}', at);
            int code = Integer.parseInt(in.substring(at + 1, end), 16);
            at = end + 1;
            return code;
          }
          int unit = hex(4, 'u');
          if (unicode && unit >= 0xD800 && unit < 0xDC00 && in.startsWith("\\u", at)) {
            int before = at;
            at += 2;
            int low = hex(4, 'u');
            if (low >= 0xDC00 && low <= 0xDFFF) {
              return Character.toCodePoint((char) unit, (char) low);
            }
            at = before;
          }
          return unit;
        default:
          return c;
      }
    }

    private int hex(int digits, int otherwise) {
      int code = 0;
      for (int i = 0; i < digits; i++) {
        char c = at + i < in.length() ? in.charAt(at + i) : ' ';
        int digit = c < 128 ? Character.digit(c, 16) : -1;
        if (digit < 0) {
          return otherwise;
        }
        code = code * 16 + digit;
      }
      at += digits;
      return code;
    }

    private void charClass() {
      at++;
      boolean negated = at < in.length() && in.charAt(at) == '^';
      if (negated) {
        at++;
      }
      if (at < in.length() && in.charAt(at) == ']') {
        // ([] matches nothing, [^] anything)
        at++;
        out.append(negated ? "[\\x00-\\x{10FFFF}]" : "(?!)");
        return;
      }
      out.append(negated ? "[^" : "[");
      while (at < in.length() && in.charAt(at) != ']') {
        if (set()) {
          continue;
        }
        literal(member());
        if (at + 1 < in.length() && in.charAt(at) == '-' && in.charAt(at + 1) != ']') {
          int dash = at++;
          if (in.charAt(at) == '\\' && at + 1 < in.length() && "dDwWsSpP".indexOf(in.charAt(at + 1)) >= 0) {
            // (a- before a set: the dash means itself)
            at = dash + 1;
            literal('-');
          } else {
            out.append('-');
            literal(member());
          }
        }
      }
      at++;
      out.append(']');
    }

    private int member() {
      if (in.charAt(at) != '\\') {
        return codePoint();
      }
      if (in.startsWith("\\b", at)) {
        at += 2;
        return '\b';
      }
      return escaped();
    }

    /** Copies a set ({@code \d}, {@code \s}, …) of a class; false when there is none here. */
    private boolean set() {
      if (in.charAt(at) != '\\' || at + 1 >= in.length()) {
        return false;
      }
      char c = in.charAt(at + 1);
      switch (c) {
        case 'd', 'D', 'w', 'W' -> word("\\" + c);
        case 's' -> word(SPACE);
        case 'S' -> word(NOT_SPACE);
        case 'p', 'P' -> {
          if (!unicode) {
            return false;
          }
          property(c);
        }
        default -> {
          return false;
        }
      }
      return true;
    }
  }
}
