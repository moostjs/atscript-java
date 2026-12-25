package dev.atscript.db;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/** What differs from one SQL Server to another; each is asked once. */
final class MssqlServer {
  private static final Map<Database, MssqlServer> SERVERS =
      Collections.synchronizedMap(new WeakHashMap<>());

  private static final List<AtColumn> WORD =
      List.of(
          AtColumn.computed(
              "w", "w", "string", ValueKinds.computed("string"), "NVARCHAR(64)", false));

  private final Map<Integer, Boolean> languages = new ConcurrentHashMap<>();
  private final Map<Integer, Set<String>> common = new ConcurrentHashMap<>();
  private volatile Boolean vectors;

  private MssqlServer() {}

  private static MssqlServer of(Database database) {
    return SERVERS.computeIfAbsent(database, one -> new MssqlServer());
  }

  /** Whether it can tell the words of a language: 2022 cannot for each one there is. */
  static boolean knows(Database database, int lcid) {
    return of(database)
        .languages
        .computeIfAbsent(
            lcid,
            one ->
                database.count(
                        new Sql(
                            "SELECT COUNT(*) FROM sys.fulltext_languages WHERE lcid = ?",
                            List.of(one)))
                    > 0);
  }

  /** The words of a language that are in no index unless told otherwise. */
  static Set<String> common(Database database, int lcid) {
    return of(database)
        .common
        .computeIfAbsent(
            lcid,
            one ->
                database
                    .select(
                        new Sql(
                            "SELECT stopword AS w FROM sys.fulltext_system_stopwords"
                                + " WHERE language_id = ?",
                            List.of(one)),
                        WORD)
                    .stream()
                    .map(row -> ((String) row[0]).toLowerCase(Locale.ROOT))
                    .collect(Collectors.toUnmodifiableSet()));
  }

  /** Whether it has the type VECTOR, as 2025 does. */
  static boolean vectors(Database database) {
    MssqlServer server = of(database);
    if (server.vectors == null) {
      server.vectors =
          database.count(new Sql("SELECT COUNT(*) FROM sys.types WHERE name = 'vector'", List.of()))
              > 0;
    }
    return server.vectors;
  }
}
