package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import com.mongodb.client.MongoClient;
import dev.atscript.db.Database;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.MongoDatabase;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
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

  /** (connecting is left to the driver, which does it later) */
  @Test
  void usesMongoDbWhereTheAppIsOnIt() {
    WebApplicationContextRunner onMongo =
        app.withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class));
    onMongo
        .withPropertyValues("spring.mongodb.uri=mongodb://127.0.0.1:1/shop")
        .run(
            context ->
                assertThat(context).getBean(Database.class).isInstanceOf(MongoDatabase.class));
    onMongo
        .withPropertyValues("spring.mongodb.uri=mongodb://127.0.0.1:1")
        .run(context -> assertThat(context).getFailure().rootCause().hasMessageContaining("names no database"));
    app.withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class))
        .withClassLoader(new FilteredClassLoader(MongoClient.class))
        .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(Database.class));
  }

  /** (what else the app has MongoDB for is its own affair) */
  @Test
  void takesTheSqlDatabaseOfAnAppWithBoth() {
    withDatabase
        .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class))
        .withPropertyValues("spring.mongodb.uri=mongodb://127.0.0.1:1/shop")
        .run(
            context ->
                assertThat(context).getBean(Database.class).isInstanceOf(JdbcDatabase.class));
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

  /** (a document of OpenAPI 3.0 cannot hold the schemas) */
  @Test
  void describesTheApiWhereTheAppDoes() {
    app.run(context -> assertThat(context).hasSingleBean(OpenApiTables.class));
    app.withPropertyValues("springdoc.api-docs.version=openapi_3_0")
        .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(OpenApiTables.class));
    app.withClassLoader(new FilteredClassLoader("org.springdoc", "io.swagger"))
        .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean("atscriptOpenApiTables"));
  }

  @Test
  void staysOutOfOtherApps() {
    new ApplicationContextRunner()
        .withConfiguration(AutoConfigurations.of(AtscriptAutoConfiguration.class))
        .run(context -> assertThat(context).doesNotHaveBean(AtscriptJacksonModule.class));
  }
}
