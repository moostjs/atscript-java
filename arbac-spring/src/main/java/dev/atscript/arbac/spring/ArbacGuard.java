package dev.atscript.arbac.spring;

import dev.atscript.AtNode;
import dev.atscript.arbac.GovernedTable;
import dev.atscript.arbac.Grant;
import dev.atscript.db.ActionRules;
import dev.atscript.db.ReadRules;
import dev.atscript.db.WriteRules;
import dev.atscript.spring.AtListController;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.LateBodyCheck;
import dev.atscript.spring.TableGuard;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Has the roles decide: about every endpoint of the controllers of tables and lists, and about those
 * of others that are annotated for it.
 */
final class ArbacGuard
    implements TableGuard, LateBodyCheck, WebMvcConfigurer, HandlerInterceptor,
        HandlerMethodArgumentResolver {
  private final CurrentAccess<?> access;
  private volatile Map<Object, GovernedTable> tables = Map.of();
  private volatile Map<Object, Served> served = Map.of();

  /** What each endpoint is called; null as the resource of one that is not governed. */
  private final Map<Asked, GovernedTable.Name> names = new ConcurrentHashMap<>();

  /** (controllers of one base class share its methods, but not what is said of each) */
  private record Asked(Class<?> controller, Method method) {
    static Asked of(HandlerMethod method) {
      return new Asked(method.getBeanType(), method.getMethod());
    }
  }

  private static final GovernedTable.Name OPEN = new GovernedTable.Name("", "");

  ArbacGuard(CurrentAccess<?> access) {
    this.access = access;
  }

  // ── What there is ─────────────────────────────────────────────────────────

  @Override
  public void serves(List<Served> all) {
    Map<Object, GovernedTable> tables = new IdentityHashMap<>();
    Map<Object, Served> served = new IdentityHashMap<>();
    for (Served one : all) {
      tables.put(one.controller(), governed(one));
      served.put(one.controller(), one);
    }
    access.serves(List.copyOf(tables.values()));
    this.tables = tables;
    this.served = served;
  }

  private static GovernedTable governed(Served one) {
    Class<?> type = ClassUtils.getUserClass(one.controller());
    ArbacResource named = AnnotatedElementUtils.findMergedAnnotation(type, ArbacResource.class);
    String resource = named != null ? named.value() : one.type().id();
    Map<String, GovernedTable.Name> all = new HashMap<>();
    for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type)) {
      if (!AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class)) {
        continue;
      }
      ArbacResource own = AnnotatedElementUtils.findMergedAnnotation(method, ArbacResource.class);
      ArbacAction action = AnnotatedElementUtils.findMergedAnnotation(method, ArbacAction.class);
      String endpoint = TableGuard.endpoint(new HandlerMethod(one.controller(), method));
      GovernedTable.Name name =
          new GovernedTable.Name(
              own == null ? resource : own.value(), action == null ? endpoint : action.value());
      GovernedTable.Name other = all.put(endpoint, name);
      if (other != null && !other.equals(name)) {
        throw new IllegalStateException(
            type.getName() + " has several endpoints called \"" + endpoint + "\", which roles know as "
                + other + " and as " + name + ": give the methods names of their own");
      }
    }
    Map<String, GovernedTable.Name> others = new HashMap<>(all);
    others
        .entrySet()
        .removeIf(e -> e.getValue().equals(new GovernedTable.Name(resource, e.getKey())));
    return new GovernedTable(one.type(), one.table(), resource, others);
  }

  private GovernedTable governed(Object controller) {
    GovernedTable table = tables.get(controller);
    if (table == null) {
      throw new IllegalStateException(
          controller.getClass().getName() + " serves a table, but at no path: roles cannot decide");
    }
    return table;
  }

  // ── Tables ────────────────────────────────────────────────────────────────

  @Override
  public ReadRules reads(Served served, String endpoint) {
    GovernedTable table = governed(served.controller());
    return endpoint.equals(ACTIONS)
        ? access.permissions().offers(table, served.actions(), served.offers())
        : access.permissions().reads(table, endpoint);
  }

  @Override
  public ReadRules targets(Served served, String action) {
    return access.permissions().targets(governed(served.controller()), action);
  }

  @Override
  public WriteRules writes(Served served, String endpoint) {
    return access.permissions().writes(governed(served.controller()), endpoint);
  }

  @Override
  public ActionRules actions(Served served) {
    return access.permissions().actions(governed(served.controller()));
  }

  @Override
  public Map<String, Object> meta(Served served, Map<String, Object> all) {
    return access.permissions().meta(governed(served.controller()), all);
  }

  @Override
  public Map<String, Object> form(Served served, AtNode type, Map<String, Object> told) {
    return access.permissions().form(type, told);
  }

  // ── Before any endpoint ───────────────────────────────────────────────────

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(this).order(Ordered.HIGHEST_PRECEDENCE);
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (handler instanceof HandlerMethod method) {
      check(method);
    }
    return true;
  }

  @Override
  public void checkAgain(HttpServletRequest request, HandlerMethod method) {
    access.refresh();
    check(method);
  }

  private void check(HandlerMethod method) {
    Object controller = TableGuard.controller(method);
    if (controller instanceof AtReadOnlyTableController<?>
        || controller instanceof AtListController<?>) {
      GovernedTable table = governed(controller);
      String endpoint = TableGuard.endpoint(method);
      if (!open(method, endpoint)) {
        if (endpoint.equals(ACTIONS)) {
          Served one = served.get(controller);
          access.permissions().offers(table, one.actions(), one.offers());
        } else {
          access.permissions().require(table, endpoint);
        }
      }
      return;
    }
    GovernedTable.Name name = names.computeIfAbsent(Asked.of(method), key -> name(method));
    if (name != OPEN) {
      access.require(name.resource(), name.action());
    }
  }

  /** (those of the table itself are not: they ask for their rules anyway) */
  private static boolean open(HandlerMethod method, String endpoint) {
    return method.hasMethodAnnotation(ArbacPublic.class)
        && endpoint.equals(method.getMethod().getName());
  }

  private static GovernedTable.Name name(HandlerMethod method) {
    Class<?> type = ClassUtils.getUserClass(method.getBeanType());
    ArbacResource shared = AnnotatedElementUtils.findMergedAnnotation(type, ArbacResource.class);
    ArbacResource own = method.getMethodAnnotation(ArbacResource.class);
    ArbacAction action = method.getMethodAnnotation(ArbacAction.class);
    if (shared == null && own == null && action == null
        || method.hasMethodAnnotation(ArbacPublic.class)) {
      return OPEN;
    }
    return new GovernedTable.Name(
        own != null ? own.value() : shared != null ? shared.value() : type.getSimpleName(),
        action == null ? method.getMethod().getName() : action.value());
  }

  // ── The grant, as a parameter ─────────────────────────────────────────────

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(this);
  }

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return parameter.getParameterType() == Grant.class;
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer container,
      NativeWebRequest request,
      WebDataBinderFactory binders) {
    HandlerMethod method =
        (HandlerMethod)
            request.getAttribute(
                HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE, NativeWebRequest.SCOPE_REQUEST);
    Object controller = TableGuard.controller(method);
    GovernedTable table = tables.get(controller);
    if (table != null) {
      return access.permissions().require(table, TableGuard.endpoint(method));
    }
    GovernedTable.Name name = names.computeIfAbsent(Asked.of(method), key -> name(method));
    if (name == OPEN) {
      throw new IllegalStateException(
          method.getShortLogMessage() + " takes a Grant, but roles do not decide about it");
    }
    return access.require(name.resource(), name.action());
  }
}
