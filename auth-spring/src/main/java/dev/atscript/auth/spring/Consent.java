package dev.atscript.auth.spring;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Something a user is asked to agree to.
 *
 * @param text what the form says; it may have links as Markdown has them
 * @param required what a user is told who does not agree, or null where they need not
 * @param version of what they agree to, or null
 */
public record Consent(String id, String text, String required, String version) {
  /**
   * What a user has answered.
   *
   * @param version the one they were shown, or null
   * @param at when, in milliseconds since 1970
   */
  public record Answer(String id, boolean accepted, String version, long at) {}

  Map<String, Object> told() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("id", id);
    out.put("text", text);
    if (required != null) {
      out.put("required", required);
    }
    if (version != null) {
      out.put("version", version);
    }
    return out;
  }
}
