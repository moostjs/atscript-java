package dev.atscript.arbac.spring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.atscript.arbac.Arbac;
import dev.atscript.arbac.Subject;
import dev.atscript.arbac.UserTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtListController;
import dev.atscript.spring.AtscriptAutoConfiguration;
import dev.atscript.spring.OfflineOwner;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

class ArbacAutoConfigurationTest {
  private final WebApplicationContextRunner app =
      new WebApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  ArbacAutoConfiguration.class,
                  AtscriptAutoConfiguration.class,
                  WebMvcAutoConfiguration.class));

  @RestController
  @RequestMapping("/levels")
  static class OwnRules extends AtListController<Served.Any> {
    OwnRules() {
      super(Served.type("values.as#Level"), List.of());
    }

    @Override
    protected ReadRules rules() {
      return ReadRules.ALL;
    }
  }

  @RestController
  @RequestMapping("/levels")
  static class SameNames extends AtListController<Served.Any> {
    SameNames() {
      super(Served.type("values.as#Level"), List.of());
    }

    @GetMapping("/export")
    @ArbacAction("exportAll")
    String export() {
      return "";
    }

    @GetMapping("/export/{id}")
    String export(@PathVariable("id") String id) {
      return id;
    }
  }

  @AfterEach
  void signOut() {
    SecurityContextHolder.clearContext();
  }

  /** (or everything would be open, or nothing) */
  @Test
  void anAppWithoutRolesDoesNotStart() {
    app.run(
        context ->
            assertThat(context)
                .getFailure()
                .rootCause()
                .hasMessageContaining("declare a bean of type dev.atscript.arbac.Arbac"));
  }

  @Test
  void anAppThatCannotKnowItsUsersDoesNotStart() {
    app.withBean(Arbac.class, () -> new Arbac<String>(List.of()))
        .withClassLoader(new FilteredClassLoader(SecurityContextHolder.class))
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("dev.atscript.arbac.spring.CurrentSubject"));
  }

  @Test
  void aControllerWithRulesOfItsOwnStopsTheApp() {
    app.withBean(Arbac.class, () -> new Arbac<String>(List.of()))
        .withBean(OwnRules.class)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .rootCause()
                    .hasMessageContaining("OwnRules overrides rules()"));
  }

  /** (one of them would be allowed by what is said of the other) */
  @Test
  void endpointsOfOneNameThatRolesKnowByTwoStopTheApp() {
    app.withBean(Arbac.class, () -> new Arbac<String>(List.of()))
        .withBean(SameNames.class)
        .run(
            context ->
                assertThat(context)
                    .getFailure()
                    .hasMessageContaining("several endpoints called \"export\""));
  }

  @Test
  void rowsABrowserKeepsBelongToTheUserOfTheRoles() {
    WebApplicationContextRunner roles =
        app.withBean(Arbac.class, () -> new Arbac<Authentication>(List.of()));
    roles.run(
        context -> {
          OfflineOwner owner = context.getBean(OfflineOwner.class);
          assertThat(owner.current()).isNull();
          SecurityContextHolder.getContext()
              .setAuthentication(
                  new AnonymousAuthenticationToken(
                      "key", "nobody", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
          assertThat(owner.current()).isNull();
          SecurityContextHolder.getContext()
              .setAuthentication(new TestingAuthenticationToken("ann", "", "ROLE_clerk"));
          assertThat(owner.current()).isEqualTo("ann");
        });
    roles
        .withBean(OfflineOwner.class, () -> () -> "acme:ann")
        .run(
            context ->
                assertThat(context.getBean(OfflineOwner.class).current()).isEqualTo("acme:ann"));
  }

  @Test
  void theUserIsThatOfSpringSecurity() {
    app.withBean(Arbac.class, () -> new Arbac<Authentication>(List.of()))
        .run(
            context -> {
              CurrentSubject<?> current = context.getBean(CurrentSubject.class);
              assertThat(current.get()).isNull();
              SecurityContextHolder.getContext()
                  .setAuthentication(
                      new AnonymousAuthenticationToken(
                          "key", "guest", AuthorityUtils.createAuthorityList("ROLE_ADMIN")));
              assertThat(current.get()).isNull();
              Authentication user =
                  new TestingAuthenticationToken("ann", "x", "ROLE_clerk", "tickets:read");
              SecurityContextHolder.getContext().setAuthentication(user);
              Subject<?> subject = current.get();
              assertThat(subject.id()).isEqualTo("ann");
              assertThat(subject.roles()).containsExactly("clerk");
              assertThat(subject.attributes().get()).isSameAs(user);
            });
  }

  /** (the rest of it is in UserTableTest) */
  @Test
  void theUserMayBeInATable() {
    app.withBean(Arbac.class, () -> new Arbac<Served.Any>(List.of()))
        .withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class))
        .withBean(DataSource.class, Served::copy)
        .withUserConfiguration(Clients.class)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              CurrentSubject<?> current = context.getBean(CurrentSubject.class);
              assertThat(current.get()).isNull();
              SecurityContextHolder.getContext()
                  .setAuthentication(new TestingAuthenticationToken("2", "x", "ROLE_admin"));
              Subject<?> subject = current.get();
              assertThat(subject.id()).isEqualTo("2");
              // (this model says nothing of roles, and those of the token do not count)
              assertThat(subject.roles()).isEmpty();
              assertThat(((Served.Any) subject.attributes().get()).toMap()).containsEntry("id", 2L);
            });
  }

  @Configuration(proxyBeanMethods = false)
  static class Clients {
    @Bean
    CurrentSubject<Served.Any> current(Database database) {
      return CurrentSubject.in(new UserTable<>(Served.type("views.as#Agent"), database));
    }
  }
}
