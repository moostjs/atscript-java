package dev.atscript.spring;

import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;
import java.io.ByteArrayOutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import org.springframework.http.HttpHeaders;

/** Keeps the answer to an {@link InnerRequest}: nothing of it reaches the client. */
final class InnerResponse extends HttpServletResponseWrapper {
  private final ByteArrayOutputStream body = new ByteArrayOutputStream();
  private PrintWriter writer;
  private int status = SC_OK;
  private String type;

  /** Whether the answer is an error for the server to describe. */
  private boolean error;

  InnerResponse(HttpServletResponse outer) {
    super(outer);
  }

  byte[] body() {
    if (writer != null) {
      writer.flush();
    }
    return body.toByteArray();
  }

  boolean error() {
    return error;
  }

  // ── Status ────────────────────────────────────────────────────────────────

  @Override
  public void setStatus(int status) {
    if (!error) {
      this.status = status;
    }
  }

  @Override
  public int getStatus() {
    return status;
  }

  @Override
  public void sendError(int status) {
    resetBuffer();
    this.status = status;
    error = true;
  }

  @Override
  public void sendError(int status, String message) {
    sendError(status);
  }

  /** (to sign in, most likely: nothing was run) */
  @Override
  public void sendRedirect(String location, int status, boolean clear) {
    sendError(SC_FORBIDDEN);
  }

  @Override
  public void sendRedirect(String location) {
    sendError(SC_FORBIDDEN);
  }

  @Override
  public boolean isCommitted() {
    return error;
  }

  @Override
  public void reset() {
    resetBuffer();
    status = SC_OK;
    type = null;
  }

  @Override
  public void resetBuffer() {
    body();
    body.reset();
  }

  @Override
  public void flushBuffer() {}

  // ── Headers ───────────────────────────────────────────────────────────────

  @Override
  public void setHeader(String name, String value) {
    if (HttpHeaders.CONTENT_TYPE.equalsIgnoreCase(name)) {
      type = value;
    }
  }

  @Override
  public void addHeader(String name, String value) {
    setHeader(name, value);
  }

  @Override
  public void setIntHeader(String name, int value) {}

  @Override
  public void addIntHeader(String name, int value) {}

  @Override
  public void setDateHeader(String name, long value) {}

  @Override
  public void addDateHeader(String name, long value) {}

  @Override
  public void addCookie(Cookie cookie) {}

  @Override
  public void setContentType(String type) {
    this.type = type;
  }

  @Override
  public String getContentType() {
    return type;
  }

  @Override
  public void setContentLength(int length) {}

  @Override
  public void setContentLengthLong(long length) {}

  @Override
  public void setCharacterEncoding(String name) {}

  @Override
  public String getCharacterEncoding() {
    return StandardCharsets.UTF_8.name();
  }

  // ── Body ──────────────────────────────────────────────────────────────────

  @Override
  public PrintWriter getWriter() {
    if (writer == null) {
      writer = new PrintWriter(new OutputStreamWriter(body, StandardCharsets.UTF_8));
    }
    return writer;
  }

  @Override
  public ServletOutputStream getOutputStream() {
    return new ServletOutputStream() {
      @Override
      public void write(int one) {
        body.write(one);
      }

      @Override
      public void write(byte[] bytes, int from, int count) {
        body.write(bytes, from, count);
      }

      @Override
      public boolean isReady() {
        return true;
      }

      @Override
      public void setWriteListener(WriteListener listener) {
        throw new IllegalStateException("The request is not asynchronous");
      }
    };
  }
}
