package dev.atscript.db;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The text of a {@code $search}. Its words are divided by spaces; a {@code "quoted phrase"} is one,
 * and {@code |} between two makes them alternatives.
 */
final class SearchTerm {
  /** Whole numbers, both ends included. */
  record Range(long from, long to) {}

  private static final Pattern INTEGER = Pattern.compile("-?(?:0|[1-9][0-9]{0,15})");

  private SearchTerm() {}

  static boolean blank(String term) {
    return term.chars().allMatch(c -> JsValues.isSpace((char) c));
  }

  /** Where the word that starts at {@code from} ends; a bar is one of its own. */
  private static int end(String term, int from) {
    char first = term.charAt(from);
    if (first == '|') {
      return from + 1;
    }
    int quote = first == '"' ? term.indexOf('"', from + 1) : -1;
    if (quote > 0) {
      return quote + 1;
    }
    int at = from;
    while (at < term.length() && term.charAt(at) != '|' && !JsValues.isSpace(term.charAt(at))) {
      at++;
    }
    return at;
  }

  /** The words, those joined by bars in one group. */
  static List<List<String>> groups(String term) {
    List<List<String>> out = new ArrayList<>();
    boolean joined = false;
    for (int at = 0; at < term.length(); ) {
      if (JsValues.isSpace(term.charAt(at))) {
        at++;
        continue;
      }
      int end = end(term, at);
      if (term.charAt(at) == '|') {
        joined = true;
      } else {
        if (!joined || out.isEmpty()) {
          out.add(new ArrayList<>());
        }
        out.get(out.size() - 1).add(term.substring(at, end));
        joined = false;
      }
      at = end;
    }
    return out;
  }

  /** What is in the quotes of a phrase; null for a word. */
  static String phrase(String token) {
    return token.length() > 1 && token.startsWith("\"") && token.endsWith("\"")
        ? token.substring(1, token.length() - 1)
        : null;
  }

  /** The text as it is, with a space for each bar outside of phrases. */
  static String withoutBars(String term) {
    if (term.indexOf('|') < 0) {
      return term;
    }
    StringBuilder out = new StringBuilder(term);
    for (int at = 0; at < term.length(); ) {
      if (JsValues.isSpace(term.charAt(at))) {
        at++;
        continue;
      }
      if (term.charAt(at) == '|') {
        out.setCharAt(at, ' ');
      }
      at = end(term, at);
    }
    return out.toString();
  }

  /** The number the whole text is, or null. */
  static Long integer(String term) {
    int from = 0;
    int to = term.length();
    while (from < to && JsValues.isSpace(term.charAt(from))) {
      from++;
    }
    while (to > from && JsValues.isSpace(term.charAt(to - 1))) {
      to--;
    }
    String text = term.substring(from, to);
    if (!INTEGER.matcher(text).matches() || text.equals("-0")) {
      return null;
    }
    long n = Long.parseLong(text);
    return Math.abs(n) > Numbers.MAX_SAFE ? null : (Long) n;
  }

  /** The numbers within {@code bounds} that start with the digits of the text. */
  static List<Range> startingWith(String term, Range bounds) {
    Long n = integer(term);
    if (n == null || n < 0) {
      return List.of();
    }
    if (n == 0) {
      return bounds.from == 0 && bounds.to >= 0 ? List.of(new Range(0, 0)) : List.of();
    }
    List<Range> out = new ArrayList<>();
    for (long scale = 1; n * scale <= bounds.to; scale *= 10) {
      long from = Math.max(n * scale, bounds.from);
      long to = Math.min((n + 1) * scale - 1, bounds.to);
      if (from <= to) {
        out.add(new Range(from, to));
      }
    }
    return out;
  }
}
