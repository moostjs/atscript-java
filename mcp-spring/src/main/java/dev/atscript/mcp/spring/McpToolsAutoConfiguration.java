package dev.atscript.mcp.spring;

import dev.atscript.arbac.Grant;
import dev.atscript.arbac.spring.CurrentAccess;
import dev.atscript.spring.AtscriptAutoConfiguration;
import io.modelcontextprotocol.modern.server.McpSyncResponse;
import io.modelcontextprotocol.modern.server.feature.McpSyncTool;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpStatelessServerFeatures;
import java.util.List;
import org.springframework.ai.mcp.server.common.autoconfigure.McpServerAutoConfiguration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

/**
 * Gives the methods with {@link AtTool} to the MCP server of Spring AI, in the form of each protocol it
 * can speak. It takes the one it needs.
 */
@AutoConfiguration(
    after = AtscriptAutoConfiguration.class,
    before = McpServerAutoConfiguration.class,
    afterName = "dev.atscript.arbac.spring.ArbacAutoConfiguration")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class McpToolsAutoConfiguration {
  @Bean
  Tools atscriptTools(
      ConfigurableListableBeanFactory beans, ObjectProvider<ToolAccess> access, JsonMapper json) {
    return new Tools(beans, access.getIfAvailable(), json);
  }

  @Bean
  List<McpSyncTool> atscriptModernTools(Tools tools) {
    return tools.all().stream()
        .map(
            tool ->
                McpSyncTool.of(
                    Forms.modern(tool),
                    (context, request) ->
                        McpSyncResponse.result(Forms.modern(tool.call(request.arguments())))))
        .toList();
  }

  @Bean
  List<McpStatelessServerFeatures.SyncToolSpecification> atscriptStatelessTools(Tools tools) {
    return tools.all().stream()
        .map(
            tool ->
                new McpStatelessServerFeatures.SyncToolSpecification(
                    Forms.earlier(tool),
                    (context, request) -> Forms.earlier(tool.call(request.arguments()))))
        .toList();
  }

  @Bean
  List<McpServerFeatures.SyncToolSpecification> atscriptSessionTools(Tools tools) {
    return tools.all().stream()
        .map(
            tool ->
                new McpServerFeatures.SyncToolSpecification(
                    Forms.earlier(tool),
                    (exchange, request) -> Forms.earlier(tool.call(request.arguments()))))
        .toList();
  }

  /** The roles of an app that has some decide about its tools too. */
  @Configuration(proxyBeanMethods = false)
  @ConditionalOnClass(CurrentAccess.class)
  static class Roles {
    @Bean
    @ConditionalOnBean(CurrentAccess.class)
    ToolAccess atscriptToolAccess(CurrentAccess<?> access) {
      return new ToolAccess() {
        @Override
        public Object require(HandlerMethod method) {
          return access.require(method);
        }

        @Override
        public boolean gives(Class<?> parameter) {
          return parameter == Grant.class;
        }
      };
    }
  }
}
