package dev.atscript.spring;

import dev.atscript.db.ActionRun;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.lang.reflect.Parameter;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.core.MethodParameter;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StreamUtils;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.support.WebDataBinderFactory;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.ModelAndViewContainer;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Runs the methods annotated with {@link AtAction}: checks the request before the method is called,
 * and gives it its arguments.
 */
final class ActionSupport
    implements WebMvcConfigurer,
        HandlerInterceptor,
        HandlerMethodArgumentResolver,
        HandlerExceptionResolver,
        SmartInitializingSingleton {
  private static final String RUN = ActionRun.class.getName();

  private final ObjectProvider<RequestMappingHandlerMapping> mappings;

  ActionSupport(ObjectProvider<RequestMappingHandlerMapping> mappings) {
    this.mappings = mappings;
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(this);
  }

  @Override
  public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
    resolvers.add(this);
  }

  @Override
  public void extendHandlerExceptionResolvers(List<HandlerExceptionResolver> resolvers) {
    resolvers.add(0, this);
  }

  /** An action elsewhere would be a plain endpoint, with nothing checked: that is never meant. */
  @Override
  public void afterSingletonsInstantiated() {
    mappings.stream()
        .flatMap(mapping -> mapping.getHandlerMethods().values().stream())
        .filter(method -> method.hasMethodAnnotation(AtAction.class))
        .filter(
            method -> !AtReadOnlyTableController.class.isAssignableFrom(method.getBeanType()))
        .forEach(
            method -> {
              throw new IllegalStateException(
                  method.getShortLogMessage()
                      + ": @AtAction is for methods of an AtReadOnlyTableController");
            });
  }

  // ── Before the method ─────────────────────────────────────────────────────

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler)
      throws Exception {
    AtAction action =
        handler instanceof HandlerMethod method
            ? method.getMethodAnnotation(AtAction.class)
            : null;
    if (action == null) {
      return true;
    }
    InnerRequest.Progress progress = InnerRequest.progress(request);
    ActionRun run =
        AtReadOnlyTableController.of(((HandlerMethod) handler).getBean())
            .start(action.value(), body(request), progress != null);
    if (progress != null) {
      progress.run = run;
    }
    if (run.reply() != null) {
      write(response, run.reply());
      return false;
    }
    if (run.batches()) {
      run.target().answers(ActionSupport::answer);
    }
    request.setAttribute(RUN, run);
    return true;
  }

  @Override
  public void postHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler, ModelAndView view) {
    InnerRequest.Progress progress = InnerRequest.progress(request);
    if (progress != null) {
      progress.returned = true;
    }
  }

  static Object body(HttpServletRequest request) throws Exception {
    byte[] body = StreamUtils.copyToByteArray(request.getInputStream());
    if (body.length == 0) {
      return null;
    }
    MediaType type =
        request.getContentType() == null ? null : MediaType.parseMediaType(request.getContentType());
    if (type == null || !type.isCompatibleWith(MediaType.APPLICATION_JSON)) {
      throw new HttpMediaTypeNotSupportedException(type, List.of(MediaType.APPLICATION_JSON));
    }
    return AtTableController.parse(body);
  }

  private static void write(HttpServletResponse response, Object body) throws IOException {
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.getOutputStream().write(AtReadOnlyTableController.json(body));
  }

  /** The name of the action the current request runs, or an empty text. */
  static String current() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    return request != null
            && request.getAttribute(RUN, RequestAttributes.SCOPE_REQUEST) instanceof ActionRun run
        ? run.name()
        : "";
  }

  // ── Its arguments ─────────────────────────────────────────────────────────

  @Override
  public boolean supportsParameter(MethodParameter parameter) {
    return parameter.hasMethodAnnotation(AtAction.class)
        && ControllerActions.Kind.of(parameter.getParameter()) != null;
  }

  @Override
  public Object resolveArgument(
      MethodParameter parameter,
      ModelAndViewContainer container,
      NativeWebRequest request,
      WebDataBinderFactory binders)
      throws Exception {
    Object value = argument(parameter, request, binders);
    InnerRequest.Progress progress =
        InnerRequest.progress(request.getNativeRequest(HttpServletRequest.class));
    if (progress != null && isLast(parameter)) {
      progress.called = true;
    }
    return value;
  }

  /** Whether the method has no more parameters that are the action's own. */
  private static boolean isLast(MethodParameter parameter) {
    Parameter[] all = parameter.getExecutable().getParameters();
    return Arrays.stream(all, parameter.getParameterIndex() + 1, all.length)
        .allMatch(next -> ControllerActions.Kind.of(next) == null);
  }

  private static Object argument(
      MethodParameter parameter, NativeWebRequest request, WebDataBinderFactory binders)
      throws Exception {
    ActionRun run = (ActionRun) request.getAttribute(RUN, RequestAttributes.SCOPE_REQUEST);
    return switch (ControllerActions.Kind.of(parameter.getParameter())) {
      case RUN -> run;
      case TARGET -> run.target();
      case ROW -> run.row();
      case ROWS -> run.rows();
      case INPUT -> run.input(dev.atscript.AtType.of(parameter.getParameterType()));
      case ID -> id(run.id(), parameter, parameter.getParameterType(), request, binders);
      case IDS -> {
        MethodParameter item = parameter.nested();
        Object[] out = new Object[run.ids().size()];
        for (int i = 0; i < out.length; i++) {
          out[i] = id(run.ids().get(i), item, item.getNestedParameterType(), request, binders);
        }
        yield List.of(out);
      }
    };
  }

  private static Object id(
      Map<String, Object> id,
      MethodParameter parameter,
      Class<?> type,
      NativeWebRequest request,
      WebDataBinderFactory binders)
      throws Exception {
    if (type == Map.class || type == Object.class) {
      return id;
    }
    if (id.size() != 1) {
      throw new IllegalStateException(
          "An id of the fields " + id.keySet() + " is a Map, not a " + type.getSimpleName());
    }
    return binders
        .createBinder(request, null, "id")
        .convertIfNecessary(id.values().iterator().next(), type, parameter);
  }

  // ── After it failed ───────────────────────────────────────────────────────

  /**
   * An action that ran some of its rows tells which. (One in a transaction has run none: it is all
   * taken back.)
   */
  @Override
  public ModelAndView resolveException(
      HttpServletRequest request, HttpServletResponse response, Object handler, Exception error) {
    if (!(request.getAttribute(RUN) instanceof ActionRun run)
        || !run.batches()
        || response.isCommitted()
        || !(handler instanceof HandlerMethod method)
        || AnnotatedElementUtils.hasAnnotation(method.getMethod(), Transactional.class)
        || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), Transactional.class)) {
      return null;
    }
    Map<String, Object> summary = run.target().abort(error);
    if (summary == null) {
      return null;
    }
    InnerRequest.Progress progress = InnerRequest.progress(request);
    if (progress != null) {
      progress.aborted = summary;
    }
    try {
      write(response, summary);
    } catch (IOException e) {
      // (the client is gone)
      return null;
    }
    return new ModelAndView();
  }

  /** What Spring answers to its own exceptions. */
  private static Map<String, Object> answer(Throwable error) {
    if (!(error instanceof ErrorResponse response)) {
      return null;
    }
    HttpStatusCode status = response.getStatusCode();
    ProblemDetail problem = response.getBody();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("statusCode", status.value());
    out.put("message", problem.getDetail() == null ? problem.getTitle() : problem.getDetail());
    return out;
  }
}
