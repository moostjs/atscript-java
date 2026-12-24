package dev.atscript.accounts;

import dev.atscript.accounts.models.AppSession;
import dev.atscript.accounts.models.AppUser;
import dev.atscript.accounts.models.WorkflowState;
import dev.atscript.auth.PasswordRule;
import dev.atscript.auth.Refresh;
import dev.atscript.auth.Sessions;
import dev.atscript.auth.TableSessions;
import dev.atscript.auth.User;
import dev.atscript.auth.Users;
import dev.atscript.auth.spring.AtscriptSignIn;
import dev.atscript.db.Database;
import dev.atscript.workflow.HeldStates;
import dev.atscript.workflow.TableStates;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

@SpringBootApplication
public class AccountsApplication {
  public static void main(String[] args) {
    SpringApplication.run(AccountsApplication.class, args);
  }

  @Bean
  Users<AppUser> users(Database database) {
    return Users.of(AppUser.TYPE, database)
        .rules(PasswordRule.minLength(8), PasswordRule.digits(1))
        .deviceSecret("of the pilot only: an app has one nobody knows")
        .build();
  }

  @Bean
  Sessions sessions(Database database) {
    return Sessions.in(new TableSessions(AppSession.TYPE, database))
        .accessTime(Duration.ofMinutes(15))
        .refresh(Refresh.sliding(Duration.ofDays(14)))
        .build();
  }

  @Bean
  HeldStates states(Database database) {
    return new HeldStates(new TableStates(WorkflowState.TYPE, database), Duration.ofHours(1));
  }

  /** (that of the starter would keep the messages from who is not signed in) */
  @Bean
  SecurityFilterChain security(HttpSecurity http) throws Exception {
    return http.with(new AtscriptSignIn(), signIn -> {})
        .authorizeHttpRequests(
            all ->
                all.requestMatchers("/api/auth/**", "/api/mails").permitAll().anyRequest().authenticated())
        .build();
  }

  @Bean
  ApplicationRunner firstUser(Users<AppUser> users) {
    return args -> {
      if (users.findByHandle("ann").isEmpty()) {
        User<AppUser> ann =
            users.create("ann", "password 1", Map.of("email", "ann@example.com", "roles", List.of("admin")));
        users.activate(ann.id());
      }
    };
  }
}
