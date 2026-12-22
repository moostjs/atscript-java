package dev.atscript.query;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.List;

/** Percent-decoding, quotes and parentheses of a query string. */
final class UrlText {
  /** {@link #closeParen} results besides an index. */
  static final int UNBALANCED = -1;

  static final int NESTED_PAREN = -2;

  /** After these a quote opens a value, besides white space and the start of the text. */
  private static final String QUOTE_OPENERS = "=<>~!(,|^&{";

  private UrlText() {}

  static boolean lineEnd(char c) {
    return c == '\n' || c == '\r' || c == 0x2028 || c == 0x2029;
  }

  // ── Percent-decoding ──────────────────────────────────────────────────────

  /** {@code decodeURIComponent()}. */
  static String decode(String s) {
    String out = decodeOrNull(s);
    if (out == null) {
      throw new QuerySyntaxException("URI malformed");
    }
    return out;
  }

  /** The decoded text, or the text itself when it is not valid percent-encoding. */
  static String decodeLenient(String s) {
    String out = decodeOrNull(s);
    return out == null ? s : out;
  }

  private static String decodeOrNull(String s) {
    int percent = s.indexOf('%');
    if (percent < 0) {
      return s;
    }
    StringBuilder out = new StringBuilder(s.length());
    int from = 0;
    while (percent >= 0) {
      out.append(s, from, percent);
      int lead = octet(s, percent);
      // (C0, C1 and F5 on never start a character)
      int more = lead < 0x80 ? 0 : lead < 0xC2 ? -1 : lead < 0xE0 ? 1 : lead < 0xF0 ? 2 : 3;
      if (lead < 0 || more < 0 || lead > 0xF4) {
        return null;
      }
      int code = more == 0 ? lead : lead & (0x3F >> more);
      from = percent + 3;
      for (int i = 0; i < more; i++, from += 3) {
        int next = octet(s, from);
        if (next < 0x80 || next > 0xBF) {
          return null;
        }
        code = code << 6 | (next & 0x3F);
      }
      boolean tooLong = (more == 2 && code < 0x800) || (more == 3 && code < 0x10000);
      if (tooLong || code > 0x10FFFF || (code >= 0xD800 && code <= 0xDFFF)) {
        return null;
      }
      out.appendCodePoint(code);
      percent = s.indexOf('%', from);
    }
    return out.append(s, from, s.length()).toString();
  }

  /** The byte of the {@code %XX} at {@code at}, or -1. */
  private static int octet(String s, int at) {
    if (at + 2 >= s.length() || s.charAt(at) != '%') {
      return -1;
    }
    int high = hex(s.charAt(at + 1));
    int low = hex(s.charAt(at + 2));
    return high < 0 || low < 0 ? -1 : high * 16 + low;
  }

  private static int hex(char c) {
    return c < 128 ? Character.digit(c, 16) : -1;
  }

  // ── Quotes ────────────────────────────────────────────────────────────────

  /**
   * Finds quoted values in one text. Once a quote never closes, no later one can (the failed scan
   * passed over each as escaped), so later scans are skipped and a run of quotes stays linear.
   */
  private static final class Quotes {
    private final String in;
    private boolean unclosed;

    Quotes(String in) {
      this.in = in;
    }

    /** The end of the quoted value opening at {@code i}, or {@code i} when none does. */
    int skip(int i) {
      if (unclosed || !atTokenStart(in, i)) {
        return i;
      }
      int close = closingQuote(in, i);
      if (close < in.length()) {
        return close;
      }
      unclosed = true;
      return i;
    }
  }

  private static boolean atTokenStart(String s, int i) {
    if (i == 0 || s.charAt(i - 1) == '+') {
      return true;
    }
    int before = charBefore(s, i);
    return QUOTE_OPENERS.indexOf(before) >= 0
        || (before <= 0xFFFF && JsValues.isSpace((char) before));
  }

  /** The character ending at {@code i}, decoded when it is percent-encoded. */
  private static int charBefore(String s, int i) {
    for (int at = i - 3; at >= Math.max(0, i - 9) && s.charAt(at) == '%'; at -= 3) {
      String decoded = decodeOrNull(s.substring(at, i));
      if (decoded != null) {
        return decoded.codePointAt(0);
      }
    }
    return s.charAt(i - 1);
  }

  /**
   * The index of the quote closing the one at {@code open}, or the length of the text. A backslash
   * escapes the next character, percent-encoded too: the value is read decoded.
   */
  static int closingQuote(String s, int open) {
    for (int i = open + 1; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\\') {
        i++;
      } else if (c == '%' && (s.startsWith("5C", i + 1) || s.startsWith("5c", i + 1))) {
        i += 3;
      } else if (c == '\'') {
        return i;
      }
    }
    return s.length();
  }

  /** The body of a quoted value, or an unquoted text with stray quotes at its ends. */
  static String unescape(String s) {
    int from = s.startsWith("'") ? 1 : 0;
    int to = s.length() > from && s.endsWith("'") ? s.length() - 1 : s.length();
    if (s.indexOf('\\') < 0) {
      return s.substring(from, to);
    }
    StringBuilder out = new StringBuilder(to - from);
    for (int i = from; i < to; i++) {
      if (s.charAt(i) == '\\' && i + 1 < to && !lineEnd(s.charAt(i + 1))) {
        i++;
      }
      out.append(s.charAt(i));
    }
    return out.toString();
  }

  // ── Structure ─────────────────────────────────────────────────────────────

  /** Splits at {@code separator}, outside parentheses and quoted values. */
  static List<String> split(String s, char separator) {
    List<String> parts = new ArrayList<>();
    Quotes quotes = new Quotes(s);
    int depth = 0;
    int start = 0;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\'') {
        i = quotes.skip(i);
      } else if (c == '(') {
        depth++;
      } else if (c == ')') {
        depth--;
      } else if (c == separator && depth == 0) {
        parts.add(s.substring(start, i));
        start = i + 1;
      }
    }
    parts.add(s.substring(start));
    return parts;
  }

  /**
   * The index of the parenthesis closing the one at {@code open}, {@link #UNBALANCED}, or, when
   * {@code nested} ones are not allowed and there is one, {@link #NESTED_PAREN}.
   */
  static int closeParen(String s, int open, boolean nested) {
    Quotes quotes = new Quotes(s);
    int depth = 0;
    for (int i = open; i < s.length(); i++) {
      char c = s.charAt(i);
      if (c == '\'') {
        i = quotes.skip(i);
      } else if (c == '(') {
        if (!nested && depth > 0) {
          return NESTED_PAREN;
        }
        depth++;
      } else if (c == ')' && --depth == 0) {
        return i;
      }
    }
    return UNBALANCED;
  }
}
