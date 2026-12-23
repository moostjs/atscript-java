package dev.atscript.db;

import dev.atscript.internal.JsValues;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The excerpt a {@code $snippet} asks for: {@code field} or {@code field:words}. The database marks
 * the words found in the whole text; what is around them is cut here.
 */
record Snippet(String field, int size) {
  private static final int DEFAULT_SIZE = 20;
  private static final int MAX_SIZE = 64;

  // (characters that stand for nothing, so no text has them)
  private static final char START = '\uFDD0';
  private static final char END = '\uFDD1';
  private static final char CUT = '\uFDD2';

  /** What {@code ts_headline} is told. */
  static final String OPTIONS =
      "StartSel=" + START + ", StopSel=" + END + ", HighlightAll=true";

  /** The start and the end of a hit, and where the text was cut. */
  static final List<Object> MARKS = List.of("" + START, "" + END, "" + CUT);

  private static final String SHAPE =
      "$snippet names a text field of the search index, optionally with a size: \"field\" or"
          + " \"field:size\"";

  /** A part of an excerpt; {@code hit} for what the search found. */
  private record Part(String text, boolean hit) {}

  static Snippet parse(String raw) {
    int colon = raw.lastIndexOf(':');
    if (raw.isEmpty() || colon == 0) {
      throw RequestException.invalidQuery("$snippet", SHAPE);
    }
    if (colon < 0) {
      return new Snippet(raw, DEFAULT_SIZE);
    }
    String digits = raw.substring(colon + 1).replaceFirst("^0+(?=[0-9])", "");
    int size = digits.matches("[0-9]{1,2}") ? Integer.parseInt(digits) : 0;
    if (size < 1 || size > MAX_SIZE) {
      throw RequestException.invalidQuery(
          "$snippet", "$snippet size must be a whole number from 1 to " + MAX_SIZE + " (words)");
    }
    return new Snippet(raw.substring(0, colon), size);
  }

  /** The excerpt of a marked text, as clients get it; empty when nothing was found in it. */
  static List<Map<String, Object>> of(Object marked, int size) {
    return marked instanceof String text && text.indexOf(START) >= 0
        ? ofClipped(clip(text, size))
        : List.of();
  }

  /** A hit, marked. */
  static String hit(String text) {
    return START + text + END;
  }

  /** The excerpt of a marked part of a text; {@code before}, {@code after}: whether there is more. */
  static List<Map<String, Object>> of(String marked, int size, boolean before, boolean after) {
    if (marked.indexOf(START) < 0) {
      return List.of();
    }
    String cut = clip(marked, size);
    return ofClipped(
        (before && cut.charAt(0) != CUT ? CUT + cut : cut)
            + (after && cut.charAt(cut.length() - 1) != CUT ? CUT : ""));
  }

  /** The same of a text the database has cut to the size. */
  static List<Map<String, Object>> ofClipped(Object marked) {
    if (!(marked instanceof String text) || text.indexOf(START) < 0) {
      return List.of();
    }
    List<Map<String, Object>> out = new ArrayList<>();
    for (Part part : parts(text)) {
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("text", part.text);
      if (part.hit) {
        entry.put("hit", true);
      }
      out.add(entry);
    }
    return out;
  }

  /**
   * The {@code size} words with the most hits, the first such ones, with about as many words before
   * the hits as after them.
   */
  private static String clip(String text, int size) {
    // (where each word starts and ends)
    List<int[]> words = new ArrayList<>();
    List<Integer> hits = new ArrayList<>();
    for (int at = 0; at < text.length(); ) {
      if (JsValues.isSpace(text.charAt(at))) {
        at++;
        continue;
      }
      int from = at;
      boolean hit = false;
      while (at < text.length() && !JsValues.isSpace(text.charAt(at))) {
        hit |= text.charAt(at++) == START;
      }
      if (hit) {
        hits.add(words.size());
      }
      words.add(new int[] {from, at});
    }
    if (words.size() <= size) {
      return text;
    }
    int bestFrom = 0;
    int bestTo = 0;
    for (int from = 0, to = 0; from < hits.size(); from++) {
      to = Math.max(to, from);
      while (to + 1 < hits.size() && hits.get(to + 1) < hits.get(from) + size) {
        to++;
      }
      if (to - from > bestTo - bestFrom) {
        bestFrom = from;
        bestTo = to;
      }
    }
    int span = hits.get(bestTo) - hits.get(bestFrom) + 1;
    int first = hits.get(bestFrom) - (size - span) / 2;
    first = Math.max(0, Math.min(first, words.size() - size));
    int last = first + size - 1;
    int start = words.get(first)[0];
    String clipped = text.substring(start, words.get(last)[1]);
    // (cut inside a phrase that is one hit)
    String before = text.substring(0, start);
    if (before.lastIndexOf(START) > before.lastIndexOf(END)) {
      clipped = START + clipped;
    }
    return (first > 0 ? CUT + clipped : clipped) + (last < words.size() - 1 ? CUT : "");
  }

  private static List<Part> parts(String text) {
    boolean cutBefore = text.charAt(0) == CUT;
    boolean cutAfter = text.charAt(text.length() - 1) == CUT;
    List<Part> out = new ArrayList<>();
    int end = text.length() - (cutAfter ? 1 : 0);
    boolean hit = false;
    for (int from = cutBefore ? 1 : 0; from < end; ) {
      int to = from;
      while (to < end && text.charAt(to) != START && text.charAt(to) != END) {
        to++;
      }
      if (to > from) {
        out.add(new Part(text.substring(from, to), hit));
      }
      hit = to < end ? text.charAt(to) == START : hit;
      from = to + 1;
    }
    if (!out.isEmpty() && !out.get(0).hit) {
      out.set(0, new Part(withoutStart(out.get(0).text, false), false));
    }
    int last = out.size() - 1;
    if (last >= 0 && !out.get(last).hit) {
      out.set(last, new Part(withoutEnd(out.get(last).text, false), false));
    }
    out.removeIf(part -> part.text.isEmpty());
    if (out.isEmpty()) {
      return out;
    }
    if (cutBefore) {
      if (out.get(0).hit) {
        out.add(0, new Part("…", false));
      } else {
        out.set(0, new Part("…" + withoutStart(out.get(0).text, true), false));
      }
    }
    if (cutAfter) {
      last = out.size() - 1;
      if (out.get(last).hit) {
        out.add(new Part("…", false));
      } else {
        out.set(last, new Part(withoutEnd(out.get(last).text, true) + "…", false));
      }
    }
    return out;
  }

  private static boolean drops(char c, boolean marksToo) {
    return JsValues.isSpace(c) || marksToo && ".,;:!?".indexOf(c) >= 0;
  }

  /** The text without the spaces, and the marks of a sentence, it starts with. */
  private static String withoutStart(String text, boolean marksToo) {
    int at = 0;
    while (at < text.length() && drops(text.charAt(at), marksToo)) {
      at++;
    }
    return text.substring(at);
  }

  private static String withoutEnd(String text, boolean marksToo) {
    int at = text.length();
    while (at > 0 && drops(text.charAt(at - 1), marksToo)) {
      at--;
    }
    return text.substring(0, at);
  }
}
