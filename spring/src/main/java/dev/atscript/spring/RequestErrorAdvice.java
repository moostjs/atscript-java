package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.db.RequestException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Answers a refused request to a table with its reason. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestErrorAdvice {
  private static final Logger LOG = LoggerFactory.getLogger(RequestErrorAdvice.class);

  private final Translating translating;

  RequestErrorAdvice(Translating translating) {
    this.translating = translating;
  }

  @ExceptionHandler(RequestException.class)
  ResponseEntity<byte[]> refused(RequestException e, HttpServletRequest request) {
    if (e.getCause() != null) {
      LOG.warn("A rule of the database refused a write: {}", e.getMessage());
    } else if (e.status() == HttpStatus.INTERNAL_SERVER_ERROR.value()) {
      // (the client learns less)
      LOG.error("{} {}: {}", request.getMethod(), request.getRequestURI(), e.getMessage());
    }
    return ResponseEntity.status(e.status())
        .contentType(MediaType.APPLICATION_JSON)
        .body(AtJson.write(e.body(translating.answering(request))).getBytes(StandardCharsets.UTF_8));
  }
}
