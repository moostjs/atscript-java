package dev.atscript.query;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.zone.ZoneRules;
import java.time.zone.ZoneRulesProvider;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The names of time zones. Java does not tell which names are the same zone, so they are read from
 * {@code time-zones.txt}, written by {@code conformance/query.ts}: a name, or {@code other=name}, a
 * line. A zone this JDK has no rules for is unknown.
 */
final class TimeZones {
  /** The zones of this JDK, by name in lower case. */
  private static final Map<String, String> RULES;

  /** The name of the zone, by each of its names in lower case. */
  private static final Map<String, String> NAMES;

  static {
    Map<String, String> rules = new HashMap<>();
    Map<String, String> names = new HashMap<>();
    ZoneRulesProvider.getAvailableZoneIds().forEach(id -> rules.put(lower(id), id));
    try (InputStream in = TimeZones.class.getResourceAsStream("time-zones.txt");
        BufferedReader lines =
            new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      for (String line = lines.readLine(); line != null; line = lines.readLine()) {
        int other = line.indexOf('=');
        String name = line.substring(other + 1);
        if (rules.containsKey(lower(name))) {
          names.put(lower(other < 0 ? name : line.substring(0, other)), name);
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    RULES = Map.copyOf(rules);
    NAMES = Map.copyOf(names);
  }

  private TimeZones() {}

  private static String lower(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  /** The name of the zone that has this name, in any case, or null. */
  static String canonical(String name) {
    return NAMES.get(lower(name));
  }

  /** The rules of a zone, by any of its names, or null. */
  static ZoneRules rules(String name) {
    String id = RULES.get(lower(name));
    return id == null ? null : ZoneRulesProvider.getRules(id, false);
  }
}
