package dev.atscript.spring;

import dev.atscript.db.Database;
import dev.atscript.db.FieldCipher;
import dev.atscript.db.JdbcDatabase;
import dev.atscript.db.Transactions;
import jakarta.servlet.ServletContext;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Everything a Spring MVC app needs to serve Atscript models. */
@Configuration(proxyBeanMethods = false)
@Import({ValidationErrorAdvice.class, RequestErrorAdvice.class})
public class AtscriptConfiguration {
  @Bean
  AtscriptJacksonModule atscriptJacksonModule() {
    return new AtscriptJacksonModule();
  }

  @Bean
  ActionSupport atscriptActions(ObjectProvider<RequestMappingHandlerMapping> mappings) {
    return new ActionSupport(mappings);
  }

  @Bean
  TablePaths atscriptTablePaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings,
      ConfigurableListableBeanFactory beans,
      ServletContext servlet) {
    return new TablePaths(mappings, beans, servlet);
  }

  /**
   * Reads and writes join the transaction of the service that asks for them. An app with {@code
   * @db.encrypted} fields has a bean with their keys.
   */
  @Bean
  @ConditionalOnMissingBean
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
        },
        cipher.getIfAvailable());
  }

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
