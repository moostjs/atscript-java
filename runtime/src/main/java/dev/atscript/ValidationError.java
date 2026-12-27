package dev.atscript;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One validation error, as clients receive it. */
public final class ValidationError {
  private final String path;
  private final String message;
  private final String code;
  private final Map<String, Object> params;
  private final boolean custom;
  private final List<ValidationError> details;

  ValidationError(
      String path,
      String message,
      String code,
      Map<String, Object> params,
      boolean custom,
      List<ValidationError> details) {
    this.path = path;
    this.message = message;
    this.code = code;
    this.params = params;
    this.custom = custom;
    this.details = details;
  }

  /** An error with the app's own text, for checks a type cannot express. */
  public static ValidationError of(String path, String message) {
    return new ValidationError(path, message, "CUSTOM", Map.of(), true, null);
  }

  /** The dotted path of the value ({@code items.0.sku}); empty for the whole value. */
  public String path() {
    return path;
  }

  public String message() {
    return message;
  }

  /** A stable code such as {@code MIN_LENGTH}; {@code CUSTOM} for a plugin's own text. */
  public String code() {
    return code;
  }

  /** The values the message is made of. */
  public Map<String, Object> params() {
    return params;
  }

  /** Whether the message is the app's own text rather than the code's. */
  public boolean custom() {
    return custom;
  }

  /** The errors of each branch of a union, or null. */
  public List<ValidationError> details() {
    return details;
  }

  /** The same error at another path. */
  public ValidationError at(String path) {
    return new ValidationError(path, message, code, params, custom, details);
  }

  /** The same error known by another code, in the words of that one unless the app has its own. */
  public ValidationError told(String code, String message, Map<String, Object> params) {
    return new ValidationError(path, custom ? this.message : message, code, params, custom, details);
  }

  ValidationError withDetails(List<ValidationError> details) {
    return new ValidationError(path, message, code, params, custom, details);
  }

  /** The error as plain values, ready to be written as JSON. */
  public Map<String, Object> toMap() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("path", path);
    out.put("message", message);
    out.put("code", code);
    out.put("params", params);
    if (custom) {
      out.put("custom", true);
    }
    if (details != null) {
      List<Object> items = new ArrayList<>(details.size());
      details.forEach(item -> items.add(item.toMap()));
      out.put("details", items);
    }
    return out;
  }

  @Override
  public String toString() {
    return path.isEmpty() ? message : path + ": " + message;
  }
}
