package dev.atscript.spring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

import com.mongodb.client.MongoClient;
import dev.atscript.db.ConstraintViolation;
import dev.atscript.db.Database;
import dev.atscript.db.DatabaseException;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.MongoDatabase;
import dev.atscript.db.RequestException;
import dev.atscript.db.Sql;
import java.nio.file.Path;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.transaction.autoconfigure.TransactionAutoConfiguration;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.TransactionDefinition;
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

  /** The database took back the first row, and would store the last one by itself. */
  @Test
  void aTransactionOfTheAppEndsWithTheDatabasesOwn(@TempDir Path dir) {
    app.withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class,
                TransactionAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:sqlite:" + dir.resolve("app.db") + "?foreign_keys=true")
        .run(
            context -> {
              Database database = context.getBean(Database.class);
              TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
              run(database, "CREATE TABLE t (id INTEGER PRIMARY KEY)");
              run(
                  database,
                  "CREATE TRIGGER own BEFORE INSERT ON t WHEN NEW.id = 2"
                      + " BEGIN SELECT RAISE(ROLLBACK, 'no'); END");
              assertThatThrownBy(
                      () ->
                          transaction.executeWithoutResult(
                              status -> {
                                run(database, "INSERT INTO t VALUES (1)");
                                for (int id = 2; id < 4; id++) {
                                  String insert = "INSERT INTO t VALUES (" + id + ")";
                                  assertThatThrownBy(() -> run(database, insert)).hasMessage("no");
                                }
                              }))
                  .isInstanceOf(RequestException.class)
                  .hasMessage("no");
              Sql count = new Sql("SELECT count(*) FROM t", List.of());
              assertThat(database.count(count)).isZero();
              transaction.executeWithoutResult(
                  status -> run(database, "INSERT INTO t VALUES (4)"));
              assertThat(database.count(count)).isEqualTo(1);
            });
  }

  /** A refused piece of work may be caught, unless a part of it is stored. */
  @Test
  void aTransactionGoesOnAfterWorkThatStoredNothing(@TempDir Path dir) {
    app.withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class,
                TransactionAutoConfiguration.class))
        .withPropertyValues(
            "spring.datasource.url=jdbc:sqlite:" + dir.resolve("app.db") + "?foreign_keys=true")
        .run(
            context -> {
              Database database = context.getBean(Database.class);
              TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
              Sql count = new Sql("SELECT count(*) FROM t", List.of());
              run(database, "CREATE TABLE t (id INTEGER PRIMARY KEY)");
              transaction.executeWithoutResult(
                  status -> {
                    run(database, "INSERT INTO t VALUES (1)");
                    refused(database, "INSERT INTO t VALUES (1)");
                  });
              assertThat(database.count(count)).isEqualTo(1);
              assertThatThrownBy(
                      () ->
                          transaction.executeWithoutResult(
                              status ->
                                  refused(
                                      database,
                                      "INSERT INTO t VALUES (2)", "INSERT INTO t VALUES (1)")))
                  .isInstanceOf(ConstraintViolation.class);
              assertThat(database.count(count)).isEqualTo(1);
            });
  }

  private static void refused(Database database, String... statements) {
    assertThatThrownBy(
            () ->
                database.transaction(
                    () -> {
                      for (String each : statements) {
                        run(database, each);
                      }
                      return null;
                    }))
        .isInstanceOf(ConstraintViolation.class);
  }

  /** The server answers the COMMIT with ROLLBACK, and neither the driver nor Spring says so. */
  @Test
  @EnabledIfSystemProperty(named = "database.url", matches = "jdbc:postgresql:.*")
  void aTransactionOfTheAppThatStoredNothingFails() {
    app.withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                DataSourceTransactionManagerAutoConfiguration.class,
                TransactionAutoConfiguration.class))
        .withPropertyValues("spring.datasource.url=" + System.getProperty("database.url"))
        .run(
            context -> {
              Database database = context.getBean(Database.class);
              TransactionTemplate transaction = context.getBean(TransactionTemplate.class);
              TransactionTemplate within = new TransactionTemplate(transaction.getTransactionManager());
              within.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
              Sql count = new Sql("SELECT count(*) FROM spring_rows", List.of());
              run(database, "DROP TABLE IF EXISTS spring_rows");
              run(database, "CREATE TABLE spring_rows (id INTEGER PRIMARY KEY)");
              try {
                assertThatThrownBy(
                        () -> transaction.executeWithoutResult(status -> twice(database)))
                    .isInstanceOf(DatabaseException.class)
                    .hasStackTraceContaining("was not stored");
                assertThat(database.count(count)).isZero();
                // (a savepoint is there for this)
                transaction.executeWithoutResult(
                    status -> {
                      run(database, "INSERT INTO spring_rows VALUES (1)");
                      assertThatThrownBy(
                              () ->
                                  within.executeWithoutResult(
                                      inner -> run(database, "INSERT INTO spring_rows VALUES (1)")))
                          .isNotNull();
                    });
                assertThat(database.count(count)).isEqualTo(1);
              } finally {
                run(database, "DROP TABLE spring_rows");
              }
            });
  }

  private static void twice(Database database) {
    run(database, "INSERT INTO spring_rows VALUES (1)");
    assertThatThrownBy(() -> run(database, "INSERT INTO spring_rows VALUES (1)")).isNotNull();
  }

  private static void run(Database database, String sql) {
    database.update(new Sql(sql, List.of()));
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
