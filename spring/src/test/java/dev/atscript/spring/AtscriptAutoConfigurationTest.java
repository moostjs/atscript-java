package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import dev.atscript.db.Database;
import dev.atscript.db.JdbcDatabase;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionTemplate;

class AtscriptAutoConfigurationTest {
  private final WebApplicationContextRunner app =
      new WebApplicationContextRunner()
          .withConfiguration(AutoConfigurations.of(AtscriptAutoConfiguration.class));

  private final WebApplicationContextRunner withDatabase =
      app.withConfiguration(
              AutoConfigurations.of(
                  DataSourceAutoConfiguration.class,
                  DataSourceTransactionManagerAutoConfiguration.class))
          .withBean(DataSource.class, () -> mock(DataSource.class));

  @Test
  void usesTheDatabaseOfTheApp() {
    withDatabase.run(
        context -> assertThat(context).getBean(Database.class).isInstanceOf(JdbcDatabase.class));
    Database own = mock(Database.class);
    withDatabase
        .withBean(Database.class, () -> own)
        .run(context -> assertThat(context).getBean(Database.class).isSameAs(own));
  }

  /** (it may serve forms only) */
  @Test
  void needsNoDatabase() {
    app.run(
        context ->
            assertThat(context)
                .hasNotFailed()
                .doesNotHaveBean(Database.class)
                .hasSingleBean(AtscriptJacksonModule.class));
    app.withClassLoader(
            new FilteredClassLoader(
                TransactionTemplate.class,
                TransactionAwareDataSourceProxy.class,
                TomcatServletWebServerFactory.class))
        .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(Database.class));
  }

  @Test
  void staysOutOfOtherApps() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AtscriptAutoConfiguration.class))
        .run(context -> assertThat(context).doesNotHaveBean(AtscriptJacksonModule.class));
  }
}
