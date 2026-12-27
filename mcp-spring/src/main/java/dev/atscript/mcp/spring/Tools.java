package dev.atscript.mcp.spring;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

/** The tools of the app: found by the types of its beans, none of which is made for it. */
final class Tools {
  private final List<Tool> all = new ArrayList<>();

  Tools(ConfigurableListableBeanFactory beans, ToolAccess access, JsonMapper json) {
    Map<String, HandlerMethod> names = new HashMap<>();
    for (String bean : beans.getBeanDefinitionNames()) {
      Class<?> type = beans.getType(bean, false);
      if (type == null || type.getName().startsWith("org.springframework.")) {
        continue;
      }
      Map<Method, AtTool> found =
          MethodIntrospector.selectMethods(
              ClassUtils.getUserClass(type),
              (MethodIntrospector.MetadataLookup<AtTool>)
                  method -> AnnotatedElementUtils.findMergedAnnotation(method, AtTool.class));
      found.forEach(
          (method, told) -> {
            HandlerMethod at =
                new HandlerMethod(bean, beans, AopUtils.selectInvocableMethod(method, type));
            Tool tool = new Tool(told, at, access, json);
            HandlerMethod other = names.putIfAbsent(tool.name, at);
            if (other != null) {
              throw new IllegalStateException(
                  "Two tools are called \"" + tool.name + "\": " + other.getShortLogMessage()
                      + " and " + at.getShortLogMessage());
            }
            all.add(tool);
          });
    }
    all.sort((a, b) -> a.name.compareTo(b.name));
  }

  List<Tool> all() {
    return all;
  }
}
