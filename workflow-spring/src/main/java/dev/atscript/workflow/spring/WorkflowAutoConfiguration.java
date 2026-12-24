package dev.atscript.workflow.spring;

import dev.atscript.spring.AtscriptAutoConfiguration;
import dev.atscript.spring.Translating;
import dev.atscript.workflow.ContextMapper;
import dev.atscript.workflow.Outlet;
import dev.atscript.workflow.SealedStates;
import dev.atscript.workflow.StateStrategy;
import java.util.Map;
import org.springframework.beans.factory.ListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/**
 * Finds the workflows of an app. Their states are in the tokens clients have, encrypted with {@code
 * atscript.workflow.secret}, for {@code atscript.workflow.expires-after} (an hour). Beans of type {@link
 * StateStrategy} are others, under their names.
 */
@AutoConfiguration(after = AtscriptAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class WorkflowAutoConfiguration {
  @Bean(WorkflowSupport.SEALED)
  @ConditionalOnProperty("atscript.workflow.secret")
  @ConditionalOnMissingBean(name = WorkflowSupport.SEALED)
  StateStrategy sealed(
      @Value("${atscript.workflow.secret}") String secret,
      @Value("${atscript.workflow.expires-after:1h}") String time) {
    return new SealedStates(secret, DurationStyle.detectAndParse(time));
  }

  @Bean
  @ConditionalOnMissingBean
  ContextMapper atscriptWorkflowContexts(JsonMapper mapper) {
    return new JacksonContexts(mapper);
  }

  @Bean
  WorkflowSupport atscriptWorkflows(
      ListableBeanFactory beans,
      ContextMapper contexts,
      Map<String, StateStrategy> strategies,
      ObjectProvider<Outlet> outlets,
      Translating translating) {
    return new WorkflowSupport(
        beans, contexts, strategies, outlets.orderedStream().toList(), translating);
  }
}
