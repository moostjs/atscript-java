package dev.atscript.pilot;

import dev.atscript.spring.AtscriptConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import(AtscriptConfiguration.class)
public class PilotApplication {
  public static void main(String[] args) {
    SpringApplication.run(PilotApplication.class, args);
  }
}
