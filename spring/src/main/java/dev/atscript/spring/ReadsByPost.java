package dev.atscript.spring;

import dev.atscript.db.RequestException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Has {@code /query}, {@code /pages} and {@code /geo} answer to POST too, for a query that is too long
 * for an address: {@code {"q": "<what stands after the ?>"}}.
 *
 * <p>The app is asked for the GET of the same path, during the request: its rules for URLs,
 * interceptors and methods that are overridden count, and there is no second way to the rows.
 */
final class ReadsByPost implements SmartInitializingSingleton {
  /** The longest body, in bytes. */
  private static final int MOST = 1024 * 1024;

  private static final Map<String, String> TWINS =
      Map.of(TableGuard.QUERY, "queryByPost", "pages", "pagesByPost", "geo", "geoByPost");

  /** (a client that names the type twice sends {@code application/json, application/json}) */
  private static final Pattern JSON =
      Pattern.compile("application/json\\s*([;,].*)?", Pattern.CASE_INSENSITIVE);

  /** Paths that a server changes when it reads them, so that they would lead to another endpoint. */
  private static final Pattern ELSEWHERE =
      Pattern.compile("[#\\\\]|/(?:\\.|%2e){1,2}(?=[/;]|$)", Pattern.CASE_INSENSITIVE);

  private static final Pattern VARIABLE = Pattern.compile("\\{[^/]*}");
  private static final Pattern NOT_IN_A_QUERY = Pattern.compile("[#\\r\\n\\t]");

  private final ObjectProvider<RequestMappingHandlerMapping> mappings;

  ReadsByPost(ObjectProvider<RequestMappingHandlerMapping> mappings) {
    this.mappings = mappings;
  }

  // ── Endpoints ─────────────────────────────────────────────────────────────

  /**
   * (they are not annotated: Spring MVC refuses to start an app with two endpoints at one path, and one
   * of the app stays)
   */
  @Override
  public void afterSingletonsInstantiated() {
    List<RequestMappingHandlerMapping> all = mappings.stream().toList();
    Set<String> taken = new HashSet<>();
    for (RequestMappingHandlerMapping mapping : all) {
      for (RequestMappingInfo at : mapping.getHandlerMethods().keySet()) {
        Set<RequestMethod> methods = at.getMethodsCondition().getMethods();
        if (methods.isEmpty() || methods.contains(RequestMethod.POST)) {
          taken.addAll(places(at));
        }
      }
    }
    Map<Object, Boolean> read = new IdentityHashMap<>();
    for (RequestMappingHandlerMapping mapping : all) {
      mapping
          .getHandlerMethods()
          .forEach(
              (at, method) -> {
                Object controller = controller(method);
                Endpoint ours =
                    AnnotatedElementUtils.findMergedAnnotation(method.getMethod(), Endpoint.class);
                String twin = controller == null || ours == null ? null : TWINS.get(ours.value());
                if (twin == null
                    || !at.getMethodsCondition().getMethods().contains(RequestMethod.GET)) {
                  return;
                }
                boolean free = places(at).stream().noneMatch(taken::contains);
                if (free) {
                  Method post =
                      ReflectionUtils.findMethod(
                          method.getBeanType(),
                          twin,
                          HttpServletRequest.class,
                          HttpServletResponse.class);
                  mapping.registerMapping(
                      at.mutate().methods(RequestMethod.POST).build(),
                      method.getBean(),
                      AopUtils.selectInvocableMethod(post, method.getBeanType()));
                }
                read.merge(controller, free, Boolean::logicalAnd);
              });
    }
    read.forEach(
        (controller, everything) -> {
          if (controller instanceof AtListController<?> list) {
            list.readsByPost(everything);
          } else {
            ((AtReadOnlyTableController<?>) controller).readsByPost(everything);
          }
        });
  }

  /** (whatever its variables are called, a path is the same place) */
  private static List<String> places(RequestMappingInfo at) {
    return at.getPatternValues().stream().map(one -> VARIABLE.matcher(one).replaceAll("{}")).toList();
  }

  private static Object controller(HandlerMethod method) {
    Class<?> type = method.getBeanType();
    return AtReadOnlyTableController.class.isAssignableFrom(type)
            || AtListController.class.isAssignableFrom(type)
        ? TableGuard.controller(method)
        : null;
  }

  // ── Requests ──────────────────────────────────────────────────────────────

  static void answer(HttpServletRequest request, HttpServletResponse response) throws Exception {
    InnerRead inner = new InnerRead(request, query(request));
    InnerReadResponse answer = new InnerReadResponse(response);
    request
        .getRequestDispatcher(
            request.getRequestURI().substring(request.getContextPath().length()))
        .include(inner, answer);
    answer.pass();
    if (answer.error()) {
      response.sendError(answer.getStatus(), answer.message());
      return;
    }
    response.setStatus(answer.getStatus());
    if (answer.getContentType() != null) {
      response.setContentType(answer.getContentType());
    }
    byte[] body = answer.body();
    response.setContentLength(body.length);
    response.getOutputStream().write(body);
  }

  private static String query(HttpServletRequest request) throws Exception {
    String type = request.getContentType();
    if (type == null || !JSON.matcher(type).matches()) {
      throw new HttpMediaTypeNotSupportedException(type, List.of(MediaType.APPLICATION_JSON));
    }
    Object body = AtTableController.parse(body(request));
    if (!(body instanceof Map<?, ?> given) || !(given.get("q") instanceof String query)) {
      throw invalid("q", "The body must be { \"q\": \"…\" }, with the query of the address as text");
    }
    if (NOT_IN_A_QUERY.matcher(query).find()) {
      throw invalid("q", "Write \"#\" as %23 in a query, a line break as %0A and a tab as %09");
    }
    if (request.getQueryString() != null) {
      throw invalid("", "The query stands in the body: the address of a POST has none");
    }
    if (ELSEWHERE.matcher(request.getRequestURI()).find()) {
      throw invalid("", "This path cannot be read by POST");
    }
    return query.startsWith("?") ? query.substring(1) : query;
  }

  private static byte[] body(HttpServletRequest request) throws IOException {
    byte[] body =
        request.getContentLengthLong() > MOST
            ? null
            : request.getInputStream().readNBytes(MOST + 1);
    if (body == null || body.length > MOST) {
      throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
    }
    return body;
  }

  private static RequestException invalid(String path, String message) {
    return RequestException.badRequest(path, message, "INVALID_QUERY", null);
  }
}
