package dev.atscript.workflow;

import java.util.LinkedHashMap;
import java.util.Map;

/** Where a client goes after a workflow. */
public final class Go {
  private final Map<String, Object> value = new LinkedHashMap<>();

  private Go(String type) {
    value.put("type", type);
  }

  /** To a page. */
  public static Go to(String target) {
    return to(target, null);
  }

  /** @param reason why, for programs; or null */
  public static Go to(String target, String reason) {
    Go out = new Go("redirect");
    out.value.put("target", target);
    if (reason != null) {
      out.value.put("reason", reason);
    }
    return out;
  }

  /** Loads the page again. */
  public static Go reload() {
    return new Go("reload");
  }

  /** Nowhere: the screen is closed. */
  public static Go dismiss() {
    return new Go("dismiss");
  }

  Map<String, Object> value() {
    return value;
  }
}
