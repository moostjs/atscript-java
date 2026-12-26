package dev.atscript.spring;

import dev.atscript.db.ActionSource;
import dev.atscript.db.AtTable;
import jakarta.servlet.ServletContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Where the tables of the app are served, so that a client finds the rows a field refers to. Of
 * several controllers for one model the {@link org.springframework.context.annotation.Primary
 * @Primary} one counts. One for a view that writes to a table serves the rows of the table too, where
 * those have no controller of their own.
 */
final class TablePaths implements SmartInitializingSingleton {
  private static final Logger LOG = LoggerFactory.getLogger(TablePaths.class);
  private static final String META = "/meta";

  private final ObjectProvider<RequestMappingHandlerMapping> mappings;
  private final ConfigurableListableBeanFactory beans;
  private final ServletContext servlet;
  private final ObjectProvider<TableGuard> guards;
  private volatile Map<String, String> known;

  TablePaths(
      ObjectProvider<RequestMappingHandlerMapping> mappings,
      ConfigurableListableBeanFactory beans,
      ServletContext servlet,
      ObjectProvider<TableGuard> guards) {
    this.guards = guards;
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

  /** The methods that describe a table, each with the paths of the table that have no variables. */
  private Map<HandlerMethod, List<String>> tables() {
    Map<HandlerMethod, List<String>> out = new LinkedHashMap<>();
    mappings.stream()
        .flatMap(mapping -> mapping.getHandlerMethods().entrySet().stream())
        .filter(entry -> entry.getValue().hasMethodAnnotation(AtReadOnlyTableController.Meta.class))
        .forEach(
            entry ->
                out.computeIfAbsent(entry.getValue(), key -> new ArrayList<>())
                    .addAll(
                        entry.getKey().getPatternValues().stream()
                            .filter(at -> at.endsWith(META))
                            .filter(at -> at.indexOf('{') < 0 && at.indexOf('*') < 0)
                            .map(at -> at.substring(0, at.length() - META.length()))
                            .map(at -> servlet.getContextPath() + at)
                            .toList()));
    return out;
  }

  // ── Actions of other tables ───────────────────────────────────────────────

  /** Each controller annotated with {@link AtActionsFrom} is told of those of the tables it names. */
  @Override
  public void afterSingletonsInstantiated() {
    Map<HandlerMethod, List<String>> tables = tables();
    for (HandlerMethod method : tables.keySet()) {
      Set<AtActionsFrom> named =
          AnnotatedElementUtils.getMergedRepeatableAnnotations(
              ClassUtils.getUserClass(method.getBeanType()), AtActionsFrom.class);
      if (!named.isEmpty()) {
        AtReadOnlyTableController<?> view = controller(method);
        try {
          view.tableActions().offer(named.stream().map(one -> source(one, tables)).toList());
        } catch (IllegalArgumentException e) {
          throw new IllegalStateException(
              method.getBeanType().getName() + ": @AtActionsFrom: " + e.getMessage(), e);
        }
      }
    }
    TableGuard guard = guards.getIfUnique();
    if (guard != null) {
      guard.serves(
          tables.keySet().stream()
              .map(method -> method.createWithResolvedBean().getBean())
              .map(
                  bean ->
                      AtListController.guarded(bean) == null
                          ? AtReadOnlyTableController.of(bean).guarded()
                          : AtListController.guarded(bean))
              .toList());
    }
  }

  private static AtReadOnlyTableController<?> controller(HandlerMethod method) {
    return AtReadOnlyTableController.of(method.createWithResolvedBean().getBean());
  }

  private static ActionSource source(
      AtActionsFrom from, Map<HandlerMethod, List<String>> tables) {
    String name = from.value().getName();
    List<HandlerMethod> found =
        tables.keySet().stream()
            .filter(method -> ClassUtils.getUserClass(method.getBeanType()) == from.value())
            .toList();
    if (found.size() != 1) {
      throw new IllegalArgumentException(
          (found.isEmpty() ? "no" : "more than one") + " controller of the app is a " + name);
    }
    List<String> paths = tables.get(found.get(0));
    if (paths.isEmpty()) {
      throw new IllegalArgumentException(name + " is served at a path with variables");
    }
    Map<String, String> ids = new LinkedHashMap<>();
    for (String id : from.ids()) {
      int eq = id.indexOf('=');
      ids.put(
          (eq < 0 ? id : id.substring(0, eq)).trim(), (eq < 0 ? id : id.substring(eq + 1)).trim());
    }
    AtReadOnlyTableController<?> table = controller(found.get(0));
    return new ActionSource(
        table.tableActions(), paths.get(0), List.of(from.actions()), ids, () -> access(table));
  }

  /** (rules may refuse a request altogether, as they do when it is for the table itself) */
  private static ActionSource.Access access(AtReadOnlyTableController<?> table) {
    try {
      ActionSource.Access out =
          new ActionSource.Access(
              Endpoint.Now.as(table, TableGuard.ACTIONS, table::rules), table.actionRules());
      table.owner();
      return out;
    } catch (RuntimeException e) {
      if (Refusals.is(e)) {
        return null;
      }
      throw e;
    }
  }

  // ── Paths ─────────────────────────────────────────────────────────────────

  private Map<String, String> find() {
    Map<String, Set<String>> all = new HashMap<>();
    Map<String, Set<String>> primary = new HashMap<>();
    Map<String, Set<String>> views = new HashMap<>();
    tables()
        .forEach(
            (described, paths) -> {
              HandlerMethod method = described.createWithResolvedBean();
              String list = AtListController.typeOf(method.getBean());
              AtTable table =
                  list == null ? AtReadOnlyTableController.of(method.getBean()).table() : null;
              String type = list == null ? table.type().id() : list;
              String written =
                  list != null || table.entry() == null ? type : table.entry().type().id();
              if (paths.isEmpty()) {
                return;
              }
              all.computeIfAbsent(type, key -> new LinkedHashSet<>()).addAll(paths);
              if (isPrimary(described)) {
                primary.computeIfAbsent(type, key -> new LinkedHashSet<>()).addAll(paths);
                primary.computeIfAbsent(written, key -> new LinkedHashSet<>()).addAll(paths);
              }
              views.computeIfAbsent(written, key -> new LinkedHashSet<>()).addAll(paths);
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
