package dev.atscript.spring;

import dev.atscript.db.ActionRun;
import jakarta.servlet.ReadListener;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

/**
 * A POST of JSON to another endpoint of the app, made by the same client during its request. What
 * Spring MVC noted about the outer request is not seen here, nor what is noted here outside.
 */
final class InnerRequest extends HttpServletRequestWrapper {
  /** What became of the action the request is for. */
  static final class Progress {
    /** Set when the request was accepted. */
    ActionRun run;

    /** Whether the method was called, as far as can be told: its arguments were there. */
    boolean called;

    /** Whether it returned. */
    boolean returned;

    /** What to tell when it failed after some rows. */
    Map<String, Object> aborted;
  }

  private static final String PROGRESS = Progress.class.getName();
  private static final String SPRING_WEB = "org.springframework.web.";
  private static final String FILTER_APPLIED = ".FILTER_APPLIED";

  private final String uri;
  private final byte[] body;

  /** With null for those taken away. */
  private final Map<String, Object> attributes = new HashMap<>();

  final Progress progress = new Progress();

  InnerRequest(HttpServletRequest outer, String uri, byte[] body) {
    super(outer);
    this.uri = uri;
    this.body = body;
    attributes.put(PROGRESS, progress);
  }

  /** Null for a request a client made. */
  static Progress progress(HttpServletRequest request) {
    return (Progress) request.getAttribute(PROGRESS);
  }

  // ── Attributes ────────────────────────────────────────────────────────────

  /** (filters that ran once for the request do not run again) */
  private static boolean hidden(String name) {
    return name.startsWith(SPRING_WEB) && !name.endsWith(FILTER_APPLIED);
  }

  @Override
  public Object getAttribute(String name) {
    return attributes.containsKey(name)
        ? attributes.get(name)
        : hidden(name) ? null : super.getAttribute(name);
  }

  @Override
  public void setAttribute(String name, Object value) {
    attributes.put(name, value);
  }

  @Override
  public void removeAttribute(String name) {
    attributes.put(name, null);
  }

  @Override
  public Enumeration<String> getAttributeNames() {
    Set<String> out = new LinkedHashSet<>(Collections.list(super.getAttributeNames()));
    out.addAll(attributes.keySet());
    out.removeIf(name -> getAttribute(name) == null);
    return Collections.enumeration(out);
  }

  // ── Line and headers ──────────────────────────────────────────────────────

  @Override
  public String getMethod() {
    return "POST";
  }

  @Override
  public String getRequestURI() {
    return uri;
  }

  @Override
  public StringBuffer getRequestURL() {
    StringBuffer url = super.getRequestURL();
    url.setLength(url.length() - super.getRequestURI().length());
    return url.append(uri);
  }

  /** (known once the request is dispatched) */
  @Override
  public String getServletPath() {
    Object path = super.getAttribute(RequestDispatcher.INCLUDE_SERVLET_PATH);
    return path == null ? super.getServletPath() : (String) path;
  }

  @Override
  public String getPathInfo() {
    return super.getAttribute(RequestDispatcher.INCLUDE_SERVLET_PATH) == null
        ? super.getPathInfo()
        : (String) super.getAttribute(RequestDispatcher.INCLUDE_PATH_INFO);
  }

  @Override
  public String getQueryString() {
    return null;
  }

  @Override
  public String getParameter(String name) {
    return null;
  }

  @Override
  public Map<String, String[]> getParameterMap() {
    return Map.of();
  }

  @Override
  public Enumeration<String> getParameterNames() {
    return Collections.emptyEnumeration();
  }

  @Override
  public String[] getParameterValues(String name) {
    return null;
  }

  /** The value of a header that is about the body, or null for another header. */
  private String own(String name) {
    return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)
        ? getContentType()
        : HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name) ? String.valueOf(body.length) : null;
  }

  @Override
  public String getHeader(String name) {
    return own(name) == null ? super.getHeader(name) : own(name);
  }

  @Override
  public Enumeration<String> getHeaders(String name) {
    return own(name) == null
        ? super.getHeaders(name)
        : Collections.enumeration(List.of(own(name)));
  }

  @Override
  public int getIntHeader(String name) {
    return HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name)
        ? body.length
        : super.getIntHeader(name);
  }

  // ── Body ──────────────────────────────────────────────────────────────────

  @Override
  public String getContentType() {
    return MediaType.APPLICATION_JSON_VALUE;
  }

  @Override
  public String getCharacterEncoding() {
    return StandardCharsets.UTF_8.name();
  }

  @Override
  public int getContentLength() {
    return body.length;
  }

  @Override
  public long getContentLengthLong() {
    return body.length;
  }

  @Override
  public BufferedReader getReader() {
    return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
  }

  @Override
  public ServletInputStream getInputStream() {
    ByteArrayInputStream in = new ByteArrayInputStream(body);
    return new ServletInputStream() {
      @Override
      public int read() {
        return in.read();
      }

      @Override
      public int read(byte[] into, int from, int count) {
        return in.read(into, from, count);
      }

      @Override
      public boolean isFinished() {
        return in.available() == 0;
      }

      @Override
      public boolean isReady() {
        return true;
      }

      @Override
      public void setReadListener(ReadListener listener) {
        throw new IllegalStateException("The request is not asynchronous");
      }
    };
  }

  /** What came of the rows has to be known when the request returns. */
  @Override
  public boolean isAsyncSupported() {
    return false;
  }
}
