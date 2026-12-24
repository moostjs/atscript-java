package dev.atscript.auth.spring;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.auth.Lockout;
import dev.atscript.auth.PasswordHashes;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.Session;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.Users;
import dev.atscript.db.Database;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** An app with users. */
@EnableAutoConfiguration
@Import({App.Auth.class, App.Own.class})
class App {
  static final Path DIR = Path.of("../conformance/golden/accounts");
  private static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));

  @SuppressWarnings("unchecked")
  static Map<String, Object> map(Object value) {
    return (Map<String, Object>) value;
  }

  static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  record AppUser(Map<String, Object> toMap) implements AtModel {
    static final AtType<AppUser> TYPE =
        new AtType<>(AppUser.class, GRAPH.type("accounts.as", "AppUser"), row -> new AppUser(map(row)));
  }

  record AppSession(Map<String, Object> toMap) implements AtModel {
    static final AtType<AppSession> TYPE =
        new AtType<>(
            AppSession.class, GRAPH.type("accounts.as", "AppSession"), row -> new AppSession(map(row)));
  }

  @Bean
  DataSource database() throws IOException {
    Path file = Files.createTempFile("accounts", ".db");
    file.toFile().deleteOnExit();
    Files.copy(DIR.resolve("empty.db"), file, StandardCopyOption.REPLACE_EXISTING);
    return DataSourceBuilder.create().url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE").build();
  }

  @Bean
  Users<AppUser> users(Database database) {
    return Users.of(AppUser.TYPE, database)
        .hashes(PasswordHashes.DEFAULT.withWork(16, 1, 1))
        .lockout(new Lockout(3, Duration.ofMinutes(1)))
        .deviceSecret("x".repeat(32))
        .build();
  }

  @Bean
  Sessions sessions(Database database) {
    return Sessions.in(new TableSessions(AppSession.TYPE, database))
        .accessTime(Duration.ofMinutes(15))
        .refresh(Refresh.sliding(Duration.ofDays(14)))
        .build();
  }

  @RestController
  @RequestMapping("/api/auth")
  static class Auth extends AtAuthController {
    /** (what the app adds is as closed as the rest) */
    @GetMapping("more")
    String more() {
      return "more";
    }
  }

  @RestController
  static class Own {
    @GetMapping("/who")
    String who(@AuthenticationPrincipal Session session) {
      return AtJson.write(session == null ? null : List.of(session.userId(), session.data()));
    }

    @PostMapping("/change")
    String change() {
      return "changed";
    }
  }
}
