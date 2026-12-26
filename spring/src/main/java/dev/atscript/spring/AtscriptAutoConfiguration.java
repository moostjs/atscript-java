package dev.atscript.spring;

import com.mongodb.client.MongoClient;
import dev.atscript.Translator;
import dev.atscript.db.Database;
import dev.atscript.db.FieldCipher;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.MongoDatabase;
import dev.atscript.db.Transactions;
import io.swagger.v3.core.converter.ModelConverter;
import jakarta.servlet.ServletContext;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springdoc.core.customizers.GlobalOperationComponentsCustomizer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.mongodb.autoconfigure.MongoConnectionDetails;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Everything a Spring MVC app needs to serve Atscript models. */
@AutoConfiguration(
    afterName = {
      "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
      "org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration",
      "org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration",
      "org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration"
    })
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({ValidationErrorAdvice.class, RequestErrorAdvice.class})
public class AtscriptAutoConfiguration {
  @Bean
  AtscriptJacksonModule atscriptJacksonModule() {
    return new AtscriptJacksonModule();
  }

  @Bean
  Translating atscriptTranslating(ObjectProvider<Translator> translator) {
    return new Translating(translator.getIfAvailable());
  }

  @Bean
  ActionSupport atscriptActions(ObjectProvider<RequestMappingHandlerMapping> mappings) {
    return new ActionSupport(mappings);
  }

  @Bean
  LateBodies.Clock atscriptRequestClock() {
    return new LateBodies.Clock();
  }

  @Bean
  LateBodies.Filter atscriptBodyFilter() {
    return new LateBodies.Filter();
  }

  @Bean
  LateBodies atscriptLateBodies(
      ObjectProvider<LateBodyCheck> checks, ObjectProvider<RequestMappingHandlerAdapter> adapters) {
    return new LateBodies(checks, adapters);
  }

  @Bean
  TablePaths atscriptTablePaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings,
      ConfigurableListableBeanFactory beans,
      ServletContext servlet,
      ObjectProvider<TableGuard> guards) {
    return new TablePaths(mappings, beans, servlet, guards);
  }

  @Bean
  ReadsByPost atscriptReadsByPost(ObjectProvider<RequestMappingHandlerMapping> mappings) {
    return new ReadsByPost(mappings);
  }

  /** The database of the app, where it has one Spring makes transactions for. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass({TransactionTemplate.class, TransactionAwareDataSourceProxy.class})
  @Order(1)
  static class Jdbc {
    /**
     * Reads and writes join the transaction of the service that asks for them. An app with {@code
     * @db.encrypted} fields has a bean with their keys.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({DataSource.class, PlatformTransactionManager.class})
    Database atscriptDatabase(
        DataSource source, PlatformTransactionManager manager, ObjectProvider<FieldCipher> cipher) {
      TransactionTemplate template = new TransactionTemplate(manager);
      return new JdbcDatabase(
          new TransactionAwareDataSourceProxy(source),
          new Transactions() {
            @Override
            public <T> T run(Supplier<T> work) {
              return template.execute(status -> work.get());
            }

            @Override
            public boolean active() {
              return TransactionSynchronizationManager.isActualTransactionActive();
            }

            @Override
            public void over(RuntimeException error) {
              TransactionSynchronizationManager.registerSynchronization(new Over(error));
            }

            @Override
            public void beforeCommit(Runnable check) {
              TransactionSynchronizationManager.registerSynchronization(
                  new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                      check.run();
                    }
                  });
            }

            @Override
            public RuntimeException over() {
              if (TransactionSynchronizationManager.isSynchronizationActive()) {
                for (Object each : TransactionSynchronizationManager.getSynchronizations()) {
                  if (each instanceof Over over) {
                    return over.error;
                  }
                }
              }
              return null;
            }
          },
          cipher.getIfAvailable());
    }

    /** Lets a transaction the database has taken back end with the error of that. */
    private record Over(RuntimeException error) implements TransactionSynchronization {
      @Override
      public void beforeCommit(boolean readOnly) {
        throw error;
      }
    }
  }

  /**
   * The database of an app on MongoDB. An app with a database of SQL as well gets that one, unless it
   * has a bean that says otherwise.
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass({MongoClient.class, MongoConnectionDetails.class})
  @Order(2)
  static class Mongo {
    /**
     * Services write several things together through {@link Database#transaction}. An app with {@code
     * @db.encrypted} fields has a bean with their keys.
     */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnBean({MongoClient.class, MongoConnectionDetails.class})
    Database atscriptMongoDatabase(
        MongoClient client, MongoConnectionDetails details, ObjectProvider<FieldCipher> cipher) {
      String name = details.getConnectionString().getDatabase();
      if (name == null) {
        throw new IllegalStateException(
            "spring.mongodb.uri names no database: mongodb://<host>/<database>");
      }
      return new MongoDatabase(client, name, cipher.getIfAvailable());
    }
  }

  /**
   * The models and the endpoints of tables in the OpenAPI document of an app that has springdoc. (A
   * document of OpenAPI 3.0 cannot hold JSON Schemas: such an app gets what springdoc knows.)
   */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass({GlobalOperationComponentsCustomizer.class, ModelConverter.class})
  @ConditionalOnProperty(
      name = "springdoc.api-docs.version",
      havingValue = "openapi_3_1",
      matchIfMissing = true)
  static class OpenApi {
    @Bean
    OpenApiSchemas atscriptOpenApiSchemas() {
      return new OpenApiSchemas();
    }

    @Bean
    OpenApiTables atscriptOpenApiTables(OpenApiSchemas schemas) {
      return new OpenApiTables(schemas);
    }
  }

  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(TomcatServletWebServerFactory.class)
  static class Tomcat {
    /**
     * The query language uses characters clients need not encode ({@code level{gold,basic}}), and a key
     * may hold a slash ({@code /one/a%2Fb}). Tomcat refuses both unless told otherwise.
     */
    @Bean
    WebServerFactoryCustomizer<TomcatServletWebServerFactory> atscriptUrls() {
      return factory ->
          factory.addConnectorCustomizers(
              connector -> {
                connector.setProperty("relaxedQueryChars", "^{}|\"<>[]`\\");
                connector.setEncodedSolidusHandling(EncodedSolidusHandling.PASS_THROUGH.getValue());
              });
    }
  }
}
