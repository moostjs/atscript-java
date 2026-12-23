package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.db.RequestException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Answers a refused request to a table with its reason. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestErrorAdvice {
  private final Translating translating;

  RequestErrorAdvice(Translating translating) {
    this.translating = translating;
  }

  @ExceptionHandler(RequestException.class)
  ResponseEntity<byte[]> refused(RequestException e, HttpServletRequest request) {
    return ResponseEntity.status(e.status())
        .contentType(MediaType.APPLICATION_JSON)
        .body(AtJson.write(translating.error(e.body(), request)).getBytes(StandardCharsets.UTF_8));
  }
}
