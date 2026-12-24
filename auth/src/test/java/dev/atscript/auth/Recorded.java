package dev.atscript.auth;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.db.JdbcDatabase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.sqlite.SQLiteDataSource;

/** What conformance/accounts.ts recorded. */
final class Recorded {
  static final Path DIR = Path.of(System.getProperty("accounts.dir", "../conformance/golden/accounts"));
  static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));
  static final AtType<Row> USERS = table("AppUser");
  static final AtType<Row> SESSIONS = table("AppSession");
  static final AtType<Row> PLAIN_SESSIONS = table("PlainSession");

  record Row(Map<String, Object> toMap) implements AtModel {}

  /** A clock the test sets. */
  static final class Time extends Clock {
    volatile long now = 1_750_000_000_000L;

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(now);
    }
  }

  private Recorded() {}

  private static AtType<Row> table(String name) {
    return new AtType<>(Row.class, GRAPH.type("accounts.as", name), row -> new Row(Values.map(row)));
  }

  static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  static Map<String, Object> json(String name) {
    return Values.map(AtJson.parse(read(name)));
  }

  /** A copy of a recorded database. */
  static JdbcDatabase database(String name) {
    try {
      Path file = Files.createTempFile("accounts", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve(name), file, StandardCopyOption.REPLACE_EXISTING);
      SQLiteDataSource source = new SQLiteDataSource();
      source.setUrl("jdbc:sqlite:" + file);
      return new JdbcDatabase(source);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Random values by the order they are met in: they differ between the two sides, and their order does not. */
  static final class Names {
    private static final Pattern RANDOM =
        Pattern.compile(
            "\\$scrypt\\$.*|[0-9a-f]{64}\\.[0-9a-f]{64}|[\\w-]{43}|[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}|enc1\\..*|[0-9a-f]{64}");
    private final Map<String, String> names = new HashMap<>();
    private final Map<String, String> values = new HashMap<>();

    Object named(Object value) {
      if (value instanceof String text) {
        return name(text);
      }
      if (value instanceof List<?> list) {
        return list.stream().map(this::named).toList();
      }
      if (value instanceof Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        new TreeMap<>(map)
            .forEach(
                (key, item) -> {
                  if (item != null) {
                    out.put((String) key, named(item));
                  }
                });
        return out;
      }
      return value;
    }

    private String name(String text) {
      if (!RANDOM.matcher(text).matches() || text.startsWith("00000")) {
        return text;
      }
      if (text.startsWith("enc1.")) {
        return "#sealed";
      }
      String out = names.get(text);
      if (out == null) {
        out = "#" + names.size();
        names.put(text, out);
        values.put(out, text);
        if (text.length() == 43) {
          names.put(Hmac.fingerprint(text), out + "h");
        }
      }
      return out;
    }

    Object real(Object value) {
      if (value instanceof String text) {
        return values.getOrDefault(text, text);
      }
      if (value instanceof Map<?, ?> map) {
        Map<String, Object> out = new LinkedHashMap<>();
        map.forEach((key, item) -> out.put((String) key, real(item)));
        return out;
      }
      return value instanceof List<?> list ? new ArrayList<>(list.stream().map(this::real).toList()) : value;
    }
  }
}
