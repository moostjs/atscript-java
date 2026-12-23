package dev.atscript.astest;

import dev.atscript.AtJson;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

/** The headers the tests drive the controllers with. */
final class Request {
  private Request() {}

  static HttpServletRequest current() {
    return ((ServletRequestAttributes) RequestContextHolder.currentRequestAttributes()).getRequest();
  }

  /** The value of a header, or null. */
  static String header(String name) {
    String value = current().getHeader(name);
    return value == null || value.isEmpty() ? null : value;
  }

  static List<String> list(String name) {
    String value = header(name);
    return value == null
        ? List.of()
        : Stream.of(value.split(",")).map(String::trim).filter(one -> !one.isEmpty()).toList();
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> json(String name) {
    String value = header(name);
    return value == null ? null : (Map<String, Object>) AtJson.parse(value);
  }

  /** Whether a header names the field, or an object around it. */
  static boolean names(String header, String path) {
    return list(header).stream().anyMatch(one -> path.equals(one) || path.startsWith(one + "."));
  }

  /** What is asked of the table: {@code query}, {@code pages}, {@code one}, {@code action}, … */
  static String endpoint() {
    HttpServletRequest request = current();
    // (/db/<table>/<endpoint>…)
    String[] path = request.getRequestURI().split("/", -1);
    String last = path.length > 3 ? path[3] : "";
    return switch (last) {
      case "query", "pages", "one", "geo" -> last;
      case "meta" ->
          path.length == 4 ? last : path[4].equals("form") ? "metaForm" : "metaActions";
      case "actions" -> "action";
      default ->
          switch (request.getMethod()) {
            case "POST" -> "insert";
            case "PUT" -> "replace";
            case "PATCH" -> "update";
            default -> "remove";
          };
    };
  }

  /** Answered as the TypeScript controllers of the tests answer an {@code HttpError}. */
  static ResponseStatusException refusal(int status, String message) {
    return new ResponseStatusException(HttpStatus.valueOf(status), message);
  }

  @RestControllerAdvice
  static class Refusals {
    @ExceptionHandler
    ResponseEntity<Map<String, Object>> refused(ResponseStatusException e) {
      HttpStatus status = HttpStatus.valueOf(e.getStatusCode().value());
      return ResponseEntity.status(status)
          .body(
              Map.of(
                  "statusCode", status.value(),
                  "error", status.getReasonPhrase(),
                  "message", String.valueOf(e.getReason())));
    }
  }

  static boolean reads() {
    return List.of("query", "pages", "one").contains(endpoint());
  }
}
