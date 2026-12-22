package dev.atscript.spring;

import dev.atscript.AtJson;
import dev.atscript.db.RequestException;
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
  @ExceptionHandler(RequestException.class)
  ResponseEntity<byte[]> refused(RequestException e) {
    return ResponseEntity.status(e.status())
        .contentType(MediaType.APPLICATION_JSON)
        .body(AtJson.write(e.body()).getBytes(StandardCharsets.UTF_8));
  }
}
