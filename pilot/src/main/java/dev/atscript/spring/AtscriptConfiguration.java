package dev.atscript.spring;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** Everything a Spring MVC app needs to serve Atscript models. */
@Configuration(proxyBeanMethods = false)
@Import(ValidationErrorAdvice.class)
public class AtscriptConfiguration {
  @Bean
  AtscriptJacksonModule atscriptJacksonModule() {
    return new AtscriptJacksonModule();
  }
}
