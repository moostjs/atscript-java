package dev.atscript.spring;

import dev.atscript.db.Database;
import dev.atscript.db.JdbcDatabase;
import javax.sql.DataSource;
import org.apache.tomcat.util.buf.EncodedSolidusHandling;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;

/** Everything a Spring MVC app needs to serve Atscript models. */
@Configuration(proxyBeanMethods = false)
@Import({ValidationErrorAdvice.class, RequestErrorAdvice.class})
public class AtscriptConfiguration {
  @Bean
  AtscriptJacksonModule atscriptJacksonModule() {
    return new AtscriptJacksonModule();
  }

  /** Reads join the transaction of the service that asks for them. */
  @Bean
  @ConditionalOnMissingBean
  Database atscriptDatabase(DataSource source) {
    return new JdbcDatabase(new TransactionAwareDataSourceProxy(source));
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
