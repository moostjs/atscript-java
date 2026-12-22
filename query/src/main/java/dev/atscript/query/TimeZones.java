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
 * The names of time zones. Java does not tell an alias from a canonical name, so the names are read
 * from {@code time-zones.txt}, written by {@code conformance/query.ts}: a canonical name, or {@code
 * alias=canonical}, a line. A zone this JDK has no rules for is unknown.
 */
final class TimeZones {
  /** By name in lower case, as are the two others. */
  private static final Map<String, String> RULES;

  private static final Map<String, String> CANONICAL;
  private static final Map<String, String> ALIASES;

  static {
    Map<String, String> rules = new HashMap<>();
    Map<String, String> canonical = new HashMap<>();
    Map<String, String> aliases = new HashMap<>();
    ZoneRulesProvider.getAvailableZoneIds().forEach(id -> rules.put(lower(id), id));
    try (InputStream in = TimeZones.class.getResourceAsStream("time-zones.txt");
        BufferedReader lines =
            new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
      for (String line = lines.readLine(); line != null; line = lines.readLine()) {
        int alias = line.indexOf('=');
        String name = line.substring(alias + 1);
        if (rules.containsKey(lower(name))) {
          if (alias < 0) {
            canonical.put(lower(name), name);
          } else {
            aliases.put(lower(line.substring(0, alias)), name);
          }
        }
      }
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    RULES = Map.copyOf(rules);
    CANONICAL = Map.copyOf(canonical);
    ALIASES = Map.copyOf(aliases);
  }

  private TimeZones() {}

  private static String lower(String name) {
    return name.toLowerCase(Locale.ROOT);
  }

  static String canonical(String name) {
    return CANONICAL.get(lower(name));
  }

  /** The canonical name an alias stands for, or null. */
  static String aliasOf(String name) {
    return ALIASES.get(lower(name));
  }

  /** The rules of a zone, by a canonical name or an alias, or null. */
  static ZoneRules rules(String name) {
    String id = RULES.get(lower(name));
    return id == null ? null : ZoneRulesProvider.getRules(id, false);
  }
}
