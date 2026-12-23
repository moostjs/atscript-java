package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.db.ActionSource.Batch;
import dev.atscript.db.ActionSource.Runner;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

/**
 * Runs actions by requests to their endpoints, made inside of one request of a client: rules for URLs
 * and methods, interceptors and the like see each of them as if the client had sent it.
 */
final class EndpointRunner implements Runner {
  private static final Logger LOG = LoggerFactory.getLogger(EndpointRunner.class);

  private final HttpServletRequest request;
  private final HttpServletResponse response;
  private final Translating translating;
  private InnerResponse last;
  private Exception error;

  EndpointRunner(
      HttpServletRequest request, HttpServletResponse response, Translating translating) {
    this.request = request;
    this.response = response;
    this.translating = translating;
  }

  @Override
  public Batch run(String path, Map<String, Object> body) {
    InnerRequest inner = new InnerRequest(request, path, AtReadOnlyTableController.json(body));
    last = new InnerResponse(response);
    error = null;
    try {
      request
          .getRequestDispatcher(path.substring(request.getContextPath().length()))
          .include(inner, last);
    } catch (ServletException | IOException | RuntimeException e) {
      error = e;
    }
    InnerRequest.Progress progress = inner.progress;
    if (progress.aborted != null) {
      return new Batch(true, progress.aborted, null, null);
    }
    if (progress.run != null && progress.run.reply() != null) {
      return new Batch(false, progress.run.reply(), null, null);
    }
    Map<String, Object> answer = object(last.body());
    if (error != null || last.getStatus() >= 400 || progress.called && !progress.returned) {
      Map<String, Object> failure = failure(answer);
      // (who is refused has run nothing)
      boolean ran = progress.called && !Refusals.is((int) failure.get("status"));
      if (error != null && ran) {
        LOG.error("{} failed", path, error);
      }
      return new Batch(ran, null, null, failure);
    }
    return progress.returned
        ? new Batch(
            true,
            progress.run.summary(),
            answer.get("message") instanceof String message ? message : null,
            null)
        : new Batch(false, null, null, null);
  }

  private Map<String, Object> failure(Map<String, Object> answer) {
    int status = error == null && last.getStatus() >= 400 ? last.getStatus() : 500;
    HttpStatus known = HttpStatus.resolve(status);
    Object reason = known == null ? "Failed" : known.getReasonPhrase();
    for (String key : new String[] {"title", "detail", "message"}) {
      reason = answer.get(key) instanceof String text ? text : reason;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("reason", reason);
    out.put("status", status);
    if (answer.get("code") instanceof String code) {
      out.put("code", code);
    }
    return out;
  }

  /** The JSON object of an answer, or an empty one. */
  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(byte[] body) {
    try {
      return body.length > 0
              && AtJson.parse(new String(body, StandardCharsets.UTF_8)) instanceof Map<?, ?> found
          ? (Map<String, Object>) found
          : Map.of();
    } catch (IllegalArgumentException e) {
      return Map.of();
    }
  }

  /** Answers as the last endpoint did. */
  ResponseEntity<byte[]> answer() throws Exception {
    if (error != null) {
      throw error;
    }
    if (last.error()) {
      response.sendError(last.getStatus());
      return null;
    }
    ResponseEntity.BodyBuilder out = ResponseEntity.status(last.getStatus());
    if (last.getContentType() != null) {
      out.contentType(MediaType.parseMediaType(last.getContentType()));
    }
    Map<String, Object> body = object(last.body());
    Map<String, Object> told = translating.error(body, request);
    return out.body(told == body ? last.body() : AtReadOnlyTableController.json(told));
  }
}
