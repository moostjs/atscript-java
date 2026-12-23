package dev.atscript.spring;

import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Answers a value that does not match its type with the 400 Atscript clients show in forms. */
@RestControllerAdvice
@Order(Ordered.HIGHEST_PRECEDENCE)
public class ValidationErrorAdvice {
  private final Translating translating;

  ValidationErrorAdvice(Translating translating) {
    this.translating = translating;
  }

  @ExceptionHandler(ValidationException.class)
  ResponseEntity<Map<String, Object>> invalid(ValidationException e, HttpServletRequest request) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", e.getMessage());
    body.put("statusCode", HttpStatus.BAD_REQUEST.value());
    body.put("errors", e.errors().stream().map(ValidationError::toMap).toList());
    body.put("error", HttpStatus.BAD_REQUEST.getReasonPhrase());
    return ResponseEntity.badRequest().body(translating.error(body, request));
  }

  /** A request body: the reader wraps what went wrong. */
  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<Map<String, Object>> unreadable(
      HttpMessageNotReadableException e, HttpServletRequest request) {
    for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
      if (cause instanceof ValidationException invalid) {
        return invalid(invalid, request);
      }
    }
    // (no JSON at all, or none given)
    ValidationError error = ValidationError.of("", "Malformed request body");
    return invalid(new ValidationException(List.of(error)), request);
  }
}
