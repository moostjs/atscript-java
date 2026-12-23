package dev.atscript.spring;

import dev.atscript.db.AtTable;
import jakarta.servlet.ServletContext;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Where the tables of the app are served, so that a client finds the rows a field refers to. Of
 * several controllers for one model the {@link org.springframework.context.annotation.Primary
 * @Primary} one counts. One for a view that writes to a table serves the rows of the table too, where
 * those have no controller of their own.
 */
final class TablePaths {
  private static final Logger LOG = LoggerFactory.getLogger(TablePaths.class);
  private static final String META = "/meta";

  private final ObjectProvider<RequestMappingHandlerMapping> mappings;
  private final ConfigurableListableBeanFactory beans;
  private final ServletContext servlet;
  private volatile Map<String, String> known;

  TablePaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings,
      ConfigurableListableBeanFactory beans,
      ServletContext servlet) {
    this.mappings = mappings;
    this.beans = beans;
    this.servlet = servlet;
  }

  /** The path of the table whose type has that id, or null. */
  String of(String type) {
    Map<String, String> paths = known;
    if (paths == null) {
      // (asked first by a request: every controller is there)
      paths = find();
      known = paths;
    }
    return paths.get(type);
  }

  private Map<String, String> find() {
    Map<String, Set<String>> all = new HashMap<>();
    Map<String, Set<String>> primary = new HashMap<>();
    Map<String, Set<String>> views = new HashMap<>();
    mappings.stream()
        .flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream())
        .filter(entry -> entry.getValue().hasMethodAnnotation(AtReadOnlyTableController.Meta.class))
        .forEach(
            entry -> {
              HandlerMethod method = entry.getValue().createWithResolvedBean();
              String list = AtListController.typeOf(method.getBean());
              AtTable table =
                  list == null ? AtReadOnlyTableController.of(method.getBean()).table() : null;
              String type = list == null ? table.type().id() : list;
              String written =
                  list != null || table.entry() == null ? type : table.entry().type().id();
              for (String pattern : entry.getKey().getPatternValues()) {
                if (pattern.endsWith(META) && pattern.indexOf('{') < 0 && pattern.indexOf('*') < 0) {
                  String path =
                      servlet.getContextPath()
                          + pattern.substring(0, pattern.length() - META.length());
                  all.computeIfAbsent(type, key -> new LinkedHashSet<>()).add(path);
                  if (isPrimary(entry.getValue())) {
                    primary.computeIfAbsent(type, key -> new LinkedHashSet<>()).add(path);
                    primary.computeIfAbsent(written, key -> new LinkedHashSet<>()).add(path);
                  }
                  views.computeIfAbsent(written, key -> new LinkedHashSet<>()).add(path);
                }
              }
            });
    views.forEach(all::putIfAbsent);
    Map<String, String> out = new HashMap<>();
    all.forEach(
        (type, paths) -> {
          Set<String> chosen = primary.getOrDefault(type, paths);
          if (chosen.size() == 1) {
            out.put(type, chosen.iterator().next());
          } else {
            LOG.warn(
                "\"{}\" is served at {}: clients are not told where to look for its rows. Make one of"
                    + " the controllers @Primary",
                type,
                chosen);
          }
        });
    return out;
  }

  private boolean isPrimary(HandlerMethod method) {
    return method.getBean() instanceof String name
        && beans.containsBeanDefinition(name)
        && beans.getBeanDefinition(name).isPrimary();
  }
}
