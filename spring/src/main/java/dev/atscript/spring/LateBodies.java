package dev.atscript.spring;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestEvent;
import jakarta.servlet.ServletRequestListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.multipart.MultipartRequest;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.util.WebUtils;

/**
 * Has the body of a request in before an endpoint and what it is given are asked for, and has every {@link
 * LateBodyCheck} asked again when that took long. A body that is there with the headers costs nothing.
 *
 * <p>An endpoint that reads the body itself, as a stream, gets it as it arrives, and nobody asks again.
 */
final class LateBodies implements WebMvcConfigurer, HandlerInterceptor {
  /** Any request may be this much behind what is changed meanwhile. */
  private static final long SLOW = Duration.ofSeconds(1).toNanos();

  private static final String BEGAN = LateBodies.class.getName() + ".began";

  private final ObjectProvider<LateBodyCheck> beans;
  private volatile List<LateBodyCheck> checks;

  /** What an endpoint makes of a body. */
  private final Map<Method, Takes> taken = new ConcurrentHashMap<>();

  private record Takes(boolean body, boolean form) {}

  LateBodies(ObjectProvider<LateBodyCheck> beans) {
    this.beans = beans;
  }

  /** Notes when a request began: before any filter asks who it is from. */
  static final class Clock implements ServletRequestListener {
    @Override
    public void requestInitialized(ServletRequestEvent event) {
      event.getServletRequest().setAttribute(BEGAN, System.nanoTime());
    }
  }

  /** (the last filter: what the others do with a body, or have against it, counts) */
  static final class Filter extends OncePerRequestFilter implements Ordered {
    @Override
    public int getOrder() {
      return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    protected void doFilterInternal(
        HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
      chain.doFilter(new Held(request), response);
    }
  }

  /** A request whose body can be read ahead. */
  private static final class Held extends HttpServletRequestWrapper {
    private final long began;
    private boolean asked;
    private ServletInputStream ahead;

    Held(HttpServletRequest request) {
      super(request);
      began = request.getAttribute(BEGAN) instanceof Long at ? at : System.nanoTime();
    }

    boolean slow() {
      return System.nanoTime() - began > SLOW;
    }

    void read() throws IOException {
      if (asked) {
        return;
      }
      ServletInputStream in = super.getInputStream();
      long length = getContentLengthLong();
      if (length < 0 || in.available() < length) {
        ahead = new BytesStream(in.readAllBytes());
      }
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      asked = true;
      return ahead == null ? super.getInputStream() : ahead;
    }

    @Override
    public BufferedReader getReader() throws IOException {
      asked = true;
      if (ahead == null) {
        return super.getReader();
      }
      String charset = getCharacterEncoding();
      return new BufferedReader(
          new InputStreamReader(
              ahead, charset == null ? StandardCharsets.ISO_8859_1 : Charset.forName(charset)));
    }
  }

  /** (after the roles have been asked for the first time: who may do nothing is not waited for) */
  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(this).order(Ordered.HIGHEST_PRECEDENCE + 1);
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!(handler instanceof HandlerMethod method)
        || request.getDispatcherType() != DispatcherType.REQUEST
        || InnerRequest.progress(request) != null) {
      return true;
    }
    List<LateBodyCheck> checks = this.checks;
    if (checks == null) {
      this.checks = checks = beans.orderedStream().toList();
    }
    Held held = checks.isEmpty() ? null : WebUtils.getNativeRequest(request, Held.class);
    if (held != null && isIn(request, held, method) && held.slow()) {
      checks.forEach(check -> check.checkAgain(request, method));
    }
    return true;
  }

  /** Reads the body if the endpoint is to get what is in it; false if it is not, or reads it itself. */
  private boolean isIn(HttpServletRequest request, Held held, HandlerMethod method) {
    if (WebUtils.getNativeRequest(request, MultipartRequest.class) != null) {
      return true;
    }
    Takes takes = taken.computeIfAbsent(method.getMethod(), key -> takes(method));
    String type = request.getContentType();
    boolean form =
        type != null
            && type.toLowerCase(Locale.ROOT).startsWith(MediaType.APPLICATION_FORM_URLENCODED_VALUE);
    if (form && takes.form() && request.getMethod().equals("POST")) {
      // (its fields are parameters, for which the server reads it)
      request.getParameterMap();
      return true;
    }
    if (takes.body()) {
      try {
        held.read();
      } catch (IOException e) {
        throw new HttpMessageNotReadableException(
            "I/O error while reading input message", e, new ServletServerHttpRequest(request));
      }
    }
    return takes.body() || form && takes.form();
  }

  private static Takes takes(HandlerMethod method) {
    MethodParameter[] all = method.getMethodParameters();
    boolean body =
        method.hasMethodAnnotation(AtAction.class)
            || Arrays.stream(all).anyMatch(LateBodies::isBody);
    boolean raw = Arrays.stream(all).anyMatch(LateBodies::isRaw);
    boolean fields =
        Arrays.stream(all)
            .anyMatch(
                one ->
                    one.hasParameterAnnotation(RequestParam.class)
                        || one.hasParameterAnnotation(ModelAttribute.class));
    return new Takes(body, body || fields || !raw);
  }

  private static boolean isBody(MethodParameter parameter) {
    if (HttpEntity.class.isAssignableFrom(parameter.getParameterType())) {
      return parameter.nested().getNestedParameterType() != InputStreamResource.class;
    }
    return parameter.hasParameterAnnotation(RequestBody.class)
        && parameter.getParameterType() != InputStreamResource.class;
  }

  private static boolean isRaw(MethodParameter parameter) {
    Class<?> type = parameter.getParameterType();
    return ServletRequest.class.isAssignableFrom(type)
        || WebRequest.class.isAssignableFrom(type)
        || InputStream.class.isAssignableFrom(type)
        || Reader.class.isAssignableFrom(type);
  }
}
