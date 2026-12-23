package dev.atscript.db;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** Picks the language for a client. */
public final class Languages {
  private static final Pattern TAG = Pattern.compile("\\*|[a-z]{1,8}(?:-[\\da-z]{1,8})*");
  private static final Pattern QUALITY =
      Pattern.compile("q=(0(?:\\.\\d{0,3})?|1(?:\\.0{0,3})?)", Pattern.CASE_INSENSITIVE);

  private record Range(String tag, double quality) {
    boolean covers(String language) {
      return language.equals(tag) || language.startsWith(tag + "-");
    }
  }

  private Languages() {}

  /**
   * The best of the languages an app has for an {@code Accept-Language} header: {@code de-CH} is served
   * by {@code de}, and {@code de} by {@code de-AT}. The first one when there is none, or no header.
   */
  public static String best(List<String> languages, String header) {
    List<Range> ranges = parse(header);
    List<String> open = new ArrayList<>();
    for (String language : languages) {
      if (ranges.stream()
          .noneMatch(range -> range.quality == 0 && range.covers(lower(language)))) {
        open.add(language);
      }
    }
    boolean onlyNamed =
        ranges.stream().anyMatch(range -> range.quality == 0 && range.tag.equals("*"));
    for (Range range : ranges) {
      if (range.quality == 0) {
        continue;
      }
      for (String language : open) {
        if (range.tag.equals("*")
            ? !onlyNamed || named(ranges, lower(language))
            : lower(language).equals(range.tag)) {
          return language;
        }
      }
      for (String language : open) {
        if (lower(language).startsWith(range.tag + "-")) {
          return language;
        }
      }
      for (int cut = range.tag.lastIndexOf('-');
          cut > 0;
          cut = range.tag.lastIndexOf('-', cut - 1)) {
        String shorter = range.tag.substring(0, cut);
        for (String language : open) {
          if (lower(language).equals(shorter)) {
            return language;
          }
        }
      }
    }
    return languages.get(0);
  }

  private static boolean named(List<Range> ranges, String language) {
    return ranges.stream().anyMatch(range -> range.quality > 0 && range.tag.equals(language));
  }

  private static String lower(String tag) {
    return tag.toLowerCase(Locale.ROOT);
  }

  /** The best first; those that are malformed are left out. */
  private static List<Range> parse(String header) {
    List<Range> out = new ArrayList<>();
    for (String part : header == null ? new String[0] : header.split(",")) {
      String[] parts = part.split(";", -1);
      String tag = lower(parts[0].trim());
      if (!TAG.matcher(tag).matches()) {
        continue;
      }
      double quality = 1;
      boolean valid = true;
      for (int i = 1; i < parts.length; i++) {
        String param = parts[i].trim();
        if (param.regionMatches(true, 0, "q=", 0, 2)) {
          valid = QUALITY.matcher(param).matches();
          quality = valid ? Double.parseDouble(param.substring(2)) : 0;
        }
      }
      if (valid) {
        out.add(new Range(tag, quality));
      }
    }
    out.sort(Comparator.comparingDouble(Range::quality).reversed());
    return out;
  }
}
