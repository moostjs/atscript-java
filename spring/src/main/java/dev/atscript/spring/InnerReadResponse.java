package dev.atscript.spring;

import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.springframework.http.HttpHeaders;

/** Keeps the answer to an {@link InnerRead}, with its headers: a server takes none meanwhile. */
final class InnerReadResponse extends InnerResponse {
  /** (not {@link #getResponse}: a server puts one of its own between) */
  private final HttpServletResponse client;

  private final Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

  /** The names of headers that take the place of those the client would get. */
  private final Set<String> replaced = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

  private final List<Cookie> cookies = new ArrayList<>();
  private String message;

  InnerReadResponse(HttpServletResponse client) {
    super(client);
    this.client = client;
  }

  /** The text of an error for the server to describe, or null. */
  String message() {
    return message;
  }

  @Override
  public void sendError(int status, String message) {
    sendError(status);
    this.message = message;
  }

  @Override
  public void sendRedirect(String location) {
    sendRedirect(location, SC_FOUND, true);
  }

  @Override
  public void sendRedirect(String location, int status, boolean clear) {
    if (clear) {
      resetBuffer();
    }
    setHeader(HttpHeaders.LOCATION, location);
    setStatus(status);
  }

  /** (what is about the body is told with it) */
  private static boolean ofBody(String name) {
    return HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)
        || HttpHeaders.CONTENT_LENGTH.equalsIgnoreCase(name);
  }

  /** Gives the client the headers and cookies. */
  void pass() {
    for (String name : getHeaderNames()) {
      List<String> values = headers.getOrDefault(name, List.of());
      for (int i = 0; i < values.size(); i++) {
        if (i == 0 && replaced.contains(name)) {
          client.setHeader(name, values.get(i));
        } else {
          client.addHeader(name, values.get(i));
        }
      }
    }
    cookies.forEach(client::addCookie);
  }

  @Override
  public void setHeader(String name, String value) {
    if (ofBody(name)) {
      super.setHeader(name, value);
      return;
    }
    headers.remove(name);
    replaced.add(name);
    if (value != null) {
      addHeader(name, value);
    }
  }

  @Override
  public void addHeader(String name, String value) {
    if (ofBody(name)) {
      super.addHeader(name, value);
    } else {
      headers.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
    }
  }

  @Override
  public void setIntHeader(String name, int value) {
    setHeader(name, String.valueOf(value));
  }

  @Override
  public void addIntHeader(String name, int value) {
    addHeader(name, String.valueOf(value));
  }

  @Override
  public void setDateHeader(String name, long value) {
    setHeader(name, date(value));
  }

  @Override
  public void addDateHeader(String name, long value) {
    addHeader(name, date(value));
  }

  private static String date(long value) {
    return DateTimeFormatter.RFC_1123_DATE_TIME.format(
        Instant.ofEpochMilli(value).atZone(ZoneOffset.UTC));
  }

  @Override
  public void addCookie(Cookie cookie) {
    cookies.add(cookie);
  }

  @Override
  public boolean containsHeader(String name) {
    return !getHeaders(name).isEmpty();
  }

  @Override
  public String getHeader(String name) {
    return getHeaders(name).stream().findFirst().orElse(null);
  }

  /** (with those the client gets anyway) */
  @Override
  public Collection<String> getHeaders(String name) {
    List<String> out = new ArrayList<>();
    if (!replaced.contains(name)) {
      out.addAll(client.getHeaders(name));
    }
    out.addAll(headers.getOrDefault(name, List.of()));
    return out;
  }

  @Override
  public Collection<String> getHeaderNames() {
    Set<String> out = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    out.addAll(client.getHeaderNames());
    out.removeAll(replaced);
    out.addAll(headers.keySet());
    return out;
  }
}
