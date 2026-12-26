package dev.atscript.spring;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** The GET of the path that a client reads by POST, with the query from its body. */
final class InnerRead extends InnerRequest {
  /**
   * What is about the body or the connection, and conditions: the answer to a POST is never a 304 or a
   * part.
   */
  private static final Set<String> LEFT_OUT =
      Set.of(
          "accept-encoding", "connection", "content-encoding", "content-length", "content-type",
          "expect", "if-match", "if-modified-since", "if-none-match", "if-range",
          "if-unmodified-since", "keep-alive", "range", "te", "trailer", "transfer-encoding",
          "upgrade");

  private static final Set<String> INCLUDED =
      Set.of(
          RequestDispatcher.INCLUDE_REQUEST_URI, RequestDispatcher.INCLUDE_CONTEXT_PATH,
          RequestDispatcher.INCLUDE_SERVLET_PATH, RequestDispatcher.INCLUDE_PATH_INFO,
          RequestDispatcher.INCLUDE_QUERY_STRING, RequestDispatcher.INCLUDE_MAPPING);

  private final String query;
  private Map<String, String[]> parameters;

  InnerRead(HttpServletRequest outer, String query) {
    super(outer, outer.getRequestURI(), new byte[0], null);
    this.query = query;
  }

  /** (it is for the very path of the outer one, and nothing is to look for another) */
  @Override
  public Object getAttribute(String name) {
    return INCLUDED.contains(name) ? null : super.getAttribute(name);
  }

  @Override
  public String getMethod() {
    return "GET";
  }

  @Override
  public String getQueryString() {
    return query;
  }

  // ── Parameters ────────────────────────────────────────────────────────────

  @Override
  public Map<String, String[]> getParameterMap() {
    if (parameters == null) {
      Map<String, List<String>> all = new LinkedHashMap<>();
      for (String part : query.split("&")) {
        int eq = part.indexOf('=');
        try {
          String name = decoded(eq < 0 ? part : part.substring(0, eq));
          if (!name.isEmpty()) {
            all.computeIfAbsent(name, key -> new ArrayList<>())
                .add(eq < 0 ? "" : decoded(part.substring(eq + 1)));
          }
        } catch (IllegalArgumentException e) {
          // (what cannot be decoded is no parameter for the server either)
        }
      }
      Map<String, String[]> out = new LinkedHashMap<>();
      all.forEach((name, values) -> out.put(name, values.toArray(String[]::new)));
      parameters = Collections.unmodifiableMap(out);
    }
    return parameters;
  }

  private static String decoded(String text) {
    return URLDecoder.decode(text, StandardCharsets.UTF_8);
  }

  @Override
  public String[] getParameterValues(String name) {
    return getParameterMap().get(name);
  }

  @Override
  public String getParameter(String name) {
    String[] values = getParameterValues(name);
    return values == null ? null : values[0];
  }

  @Override
  public Enumeration<String> getParameterNames() {
    return Collections.enumeration(getParameterMap().keySet());
  }

  // ── Headers ───────────────────────────────────────────────────────────────

  private static boolean leftOut(String name) {
    return LEFT_OUT.contains(name.toLowerCase(Locale.ROOT));
  }

  @Override
  public String getHeader(String name) {
    return leftOut(name) ? null : super.getHeader(name);
  }

  @Override
  public Enumeration<String> getHeaders(String name) {
    return leftOut(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
  }

  @Override
  public Enumeration<String> getHeaderNames() {
    List<String> out = new ArrayList<>(Collections.list(super.getHeaderNames()));
    out.removeIf(InnerRead::leftOut);
    return Collections.enumeration(out);
  }

  @Override
  public int getIntHeader(String name) {
    return leftOut(name) ? -1 : super.getIntHeader(name);
  }

  @Override
  public long getDateHeader(String name) {
    return leftOut(name) ? -1 : super.getDateHeader(name);
  }

  // ── Body: none ────────────────────────────────────────────────────────────

  @Override
  public String getContentType() {
    return null;
  }

  @Override
  public int getContentLength() {
    return -1;
  }

  @Override
  public long getContentLengthLong() {
    return -1;
  }

  @Override
  public ServletInputStream getInputStream() {
    return new BytesStream(new byte[0]);
  }
}
