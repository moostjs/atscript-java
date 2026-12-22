package dev.atscript.query;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.zone.ZoneRules;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Calendar buckets: the first local day ({@code YYYY-MM-DD}) of the day, week, month, quarter or
 * year an instant falls in, or its local hour ({@code YYYY-MM-DDTHH:00}).
 *
 * <p>An instant always has one local time, so labels need no rule for clock changes: a repeated hour
 * is one label over two hours, a skipped hour has none.
 */
public final class CalendarBuckets {
  /** The units, from small to large. */
  public static final List<String> BUCKET_UNITS =
      List.of("hour", "day", "week", "month", "quarter", "year");

  public static final List<String> WEEK_STARTS =
      List.of("mon", "tue", "wed", "thu", "fri", "sat", "sun");

  /** The first instant with a label: 1970-01-02T00:00Z. */
  public static final long BUCKET_MIN_INSTANT = 86_400_000L;

  /** The first instant after those with a label: 3000-01-01T00:00Z. */
  public static final long BUCKET_MAX_INSTANT = 32_503_680_000_000L;

  private static final long HOUR = 3_600_000L;
  private static final long DAY = 24 * HOUR;
  private static final int MAX_SERIES = 100_000;

  private CalendarBuckets() {}

  // ── Labels ────────────────────────────────────────────────────────────────

  /**
   * The label of an instant in epoch milliseconds; null for null and for an instant out of range.
   *
   * @param weekStart read for weeks only
   * @throws IllegalArgumentException for an unknown unit, zone or week start
   */
  public static String bucketLabel(Number ms, String unit, String tz, String weekStart) {
    // (an instant without a label gives null before the other arguments are looked at)
    return ms != null && inRange(ms.doubleValue()) ? bucketer(unit, tz, weekStart).apply(ms) : null;
  }

  /** {@link #bucketLabel} for many instants: the unit and the zone are looked up once. */
  public static Function<Number, String> bucketer(String unit, String tz, String weekStart) {
    Unit bucket = Unit.of(unit, weekStart);
    ZoneRules zone = zone(tz);
    return ms ->
        ms != null && inRange(ms.doubleValue())
            ? bucket.label(bucket.floor(local(zone, (long) Math.floor(ms.doubleValue()))))
            : null;
  }

  private static boolean inRange(double ms) {
    return ms >= BUCKET_MIN_INSTANT && ms < BUCKET_MAX_INSTANT;
  }

  /**
   * The label of the bucket after the one a label is in. The label may be of another unit. With the
   * zone of the query, an hour or a day that zone skips is stepped over.
   *
   * @throws IllegalArgumentException for a malformed label or an unknown unit, zone or week start
   */
  public static String nextBucketLabel(String label, String unit, String tz, String weekStart) {
    Unit bucket = Unit.of(unit, weekStart);
    ZoneRules zone = zone(tz);
    return bucket.label(bucket.next(parse(label), zone));
  }

  /** {@link #bucketSeries(String, String, String, String, String, int)} of at most 100 000 labels. */
  public static List<String> bucketSeries(
      String first, String last, String unit, String tz, String weekStart) {
    return bucketSeries(first, last, unit, tz, weekStart, MAX_SERIES);
  }

  /**
   * Every label from the bucket {@code first} is in to the one {@code last} is in: the axis to fill
   * the gaps of a grouped result with.
   *
   * @throws IllegalArgumentException for a malformed label, an unknown unit, zone or week start, or
   *     more than {@code maxLength} labels
   */
  public static List<String> bucketSeries(
      String first, String last, String unit, String tz, String weekStart, int maxLength) {
    Unit bucket = Unit.of(unit, weekStart);
    ZoneRules zone = zone(tz);
    long end = parse(last);
    List<String> out = new ArrayList<>();
    for (long wall = bucket.floor(parse(first)); wall <= end; wall = bucket.next(wall, zone)) {
      if (out.size() >= maxLength) {
        throw new IllegalArgumentException(
            "Calendar bucket series from \"" + first + "\" to \"" + last + "\" exceeds "
                + maxLength + " labels");
      }
      out.add(bucket.label(wall));
    }
    return out;
  }

  /**
   * The first instant of a label in a zone, in epoch milliseconds. A repeated hour starts at its
   * first occurrence; a start that a clock change skips is the instant of the change.
   *
   * @throws IllegalArgumentException for a malformed label or an unknown zone
   */
  public static long bucketStartInstant(String label, String tz) {
    long wall = parse(label);
    ZoneRules zone = zone(tz);
    return zone == null ? wall : firstInstant(zone, wall);
  }

  // ── Units ─────────────────────────────────────────────────────────────────

  /**
   * A unit over wall-clock times, in milliseconds since 1970-01-01T00:00 of the local calendar.
   *
   * @param months the months of a bucket, or 0
   * @param weekStart the ISO day a week starts on, or 0
   */
  private record Unit(boolean hours, int months, int weekStart) {
    static Unit of(String unit, String weekStart) {
      return switch (String.valueOf(unit)) {
        case "hour" -> new Unit(true, 0, 0);
        case "day" -> new Unit(false, 0, 0);
        case "week" -> {
          int day = weekStart == null ? -1 : WEEK_STARTS.indexOf(weekStart);
          if (day < 0) {
            throw new IllegalArgumentException("Unknown week start \"" + weekStart + "\"");
          }
          yield new Unit(false, 0, day + 1);
        }
        case "month" -> new Unit(false, 1, 0);
        case "quarter" -> new Unit(false, 3, 0);
        case "year" -> new Unit(false, 12, 0);
        default -> throw new IllegalArgumentException("Unknown bucket unit \"" + unit + "\"");
      };
    }

    /** The start of the bucket a wall-clock time is in. */
    long floor(long wall) {
      if (hours) {
        return Math.floorDiv(wall, HOUR) * HOUR;
      }
      long day = Math.floorDiv(wall, DAY);
      if (weekStart > 0) {
        // (1970-01-01 was a Thursday)
        return (day - Math.floorMod(day + 4 - weekStart, 7)) * DAY;
      }
      if (months == 0) {
        return day * DAY;
      }
      LocalDate date = LocalDate.ofEpochDay(day);
      int month = date.getMonthValue() - (date.getMonthValue() - 1) % months;
      return LocalDate.of(date.getYear(), month, 1).toEpochDay() * DAY;
    }

    /** The start of the bucket after the one a wall-clock time is in. */
    long next(long wall, ZoneRules zone) {
      long start = floor(wall);
      if (months > 0) {
        return LocalDate.ofEpochDay(start / DAY).plusMonths(months).toEpochDay() * DAY;
      }
      if (weekStart > 0) {
        return start + 7 * DAY;
      }
      // (only an hour or a day can be skipped whole)
      long size = hours ? HOUR : DAY;
      long next = start + size;
      return zone == null
          ? next
          : Math.floorDiv(local(zone, firstInstant(zone, next)), size) * size;
    }

    String label(long wall) {
      LocalDate date = LocalDate.ofEpochDay(Math.floorDiv(wall, DAY));
      StringBuilder out = new StringBuilder(16);
      pad(date.getYear(), 4, out);
      pad(date.getMonthValue(), 2, out.append('-'));
      pad(date.getDayOfMonth(), 2, out.append('-'));
      if (hours) {
        pad((int) (Math.floorMod(wall, DAY) / HOUR), 2, out.append('T'));
        out.append(":00");
      }
      return out.toString();
    }

    private static void pad(int n, int width, StringBuilder out) {
      String digits = Integer.toString(n);
      out.append("0".repeat(Math.max(0, width - digits.length()))).append(digits);
    }
  }

  /** The wall-clock time of a label. */
  private static long parse(String label) {
    boolean hour = label != null && label.length() == 16;
    if (hour || (label != null && label.length() == 10)) {
      String shape = hour ? "0000-00-00T00:00" : "0000-00-00";
      boolean matches = !hour || label.endsWith(":00");
      for (int i = 0; i < shape.length() && matches; i++) {
        char c = label.charAt(i);
        matches = shape.charAt(i) == '0' ? Values.digit(c) : c == shape.charAt(i);
      }
      if (matches) {
        int hours = hour ? number(label, 11, 13) : 0;
        try {
          LocalDate date =
              LocalDate.of(number(label, 0, 4), number(label, 5, 7), number(label, 8, 10));
          if (hours <= 23) {
            return date.toEpochDay() * DAY + hours * HOUR;
          }
        } catch (DateTimeException e) {
          // (no such day)
        }
      }
    }
    throw new IllegalArgumentException(
        "Invalid calendar bucket label \"" + label
            + "\" — expected YYYY-MM-DD or YYYY-MM-DDTHH:00");
  }

  private static int number(String s, int from, int to) {
    return Integer.parseInt(s, from, to, 10);
  }

  // ── Zones ─────────────────────────────────────────────────────────────────

  /** The rules of a zone, or null for UTC. */
  private static ZoneRules zone(String tz) {
    if ("UTC".equals(tz)) {
      return null;
    }
    ZoneRules rules = tz == null ? null : TimeZones.rules(tz);
    if (rules == null) {
      throw new IllegalArgumentException("Invalid time zone specified: " + tz);
    }
    return rules;
  }

  private static long offset(ZoneRules zone, long ms) {
    return zone.getOffset(Instant.ofEpochMilli(ms)).getTotalSeconds() * 1000L;
  }

  /** The wall-clock time of an instant. */
  private static long local(ZoneRules zone, long ms) {
    return zone == null ? ms : ms + offset(zone, ms);
  }

  /** The first instant with this wall-clock time, or the clock change that skips it. */
  private static long firstInstant(ZoneRules zone, long wall) {
    long best = Long.MAX_VALUE;
    for (long probe : new long[] {wall - 14 * HOUR, wall, wall + 14 * HOUR}) {
      long ms = wall - offset(zone, probe);
      if (ms < best && local(zone, ms) == wall) {
        best = ms;
      }
    }
    if (best != Long.MAX_VALUE) {
      return best;
    }
    long low = wall - 15 * HOUR;
    long high = wall + 13 * HOUR;
    while (high - low > 1) {
      long middle = Math.floorDiv(low + high, 2);
      if (local(zone, middle) >= wall) {
        high = middle;
      } else {
        low = middle;
      }
    }
    return high;
  }

  /**
   * Checks the name of a time zone, in any case. Only canonical names are accepted, and only those
   * of letters, digits and {@code _ + - /}: a name goes into SQL text.
   *
   * @return {@code {ok: true, tz}} with the canonical spelling, or {@code {ok: false, message}}
   */
  public static Map<String, Object> checkTimeZone(Object tz) {
    if (!(tz instanceof String name)) {
      return refused("Time zone must be a string");
    }
    if (!isTimeZoneName(name)) {
      return refused(
          "Invalid time zone \"" + name + "\" — use an IANA name such as \"Europe/Berlin\"");
    }
    String canonical = TimeZones.canonical(name);
    if (canonical != null) {
      Map<String, Object> out = Values.entry("ok", true);
      out.put("tz", canonical);
      return out;
    }
    String target = TimeZones.aliasOf(name);
    return refused(
        target == null
            ? "Unknown time zone \"" + name + "\""
            : "Time zone \"" + name + "\" is an alias — use \"" + target + "\"");
  }

  private static Map<String, Object> refused(String message) {
    Map<String, Object> out = Values.entry("ok", false);
    out.put("message", message);
    return out;
  }

  /** Whether a name has the characters of a time zone name, 1 to 64 of them. */
  public static boolean isTimeZoneName(String name) {
    for (int i = 0; i < name.length(); i++) {
      if (!Values.word(name.charAt(i)) && "+-/".indexOf(name.charAt(i)) < 0) {
        return false;
      }
    }
    return !name.isEmpty() && name.length() <= 64;
  }
}
