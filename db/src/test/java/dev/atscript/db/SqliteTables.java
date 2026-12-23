package dev.atscript.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** The SQLite database beside the recorded answers from it. */
final class SqliteTables {
  static final Path DIR = Path.of("../conformance/golden/sqlite");

  private SqliteTables() {}

  /** A copy, to be written to. */
  static Database open() throws IOException {
    return new JdbcDatabase(source(""), null, TableReaderTest.CIPHER);
  }

  static HikariDataSource source(String settings) throws IOException {
    Path file = Files.createTempFile("tables", ".db");
    file.toFile().deleteOnExit();
    Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
    HikariConfig config = new HikariConfig();
    config.setJdbcUrl("jdbc:sqlite:" + file + settings);
    return new HikariDataSource(config);
  }
}
