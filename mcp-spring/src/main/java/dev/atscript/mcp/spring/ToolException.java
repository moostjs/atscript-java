package dev.atscript.mcp.spring;

/**
 * An error for the assistant: it reads the message, so it can correct itself or tell its user.
 *
 * <pre>{@code
 * throw new ToolException("DAY_FULL", "The day is full", Map.of("next", "2027-01-04"));
 * }</pre>
 */
public class ToolException extends RuntimeException {
  private final String code;
  private final transient Object data;

  public ToolException(String message) {
    this(null, message, null);
  }

  /**
   * @param code what the assistant can rely on, sent before the message; or null
   * @param data what helps the assistant to correct itself, sent as JSON; or null
   */
  public ToolException(String code, String message, Object data) {
    super(message);
    this.code = code;
    this.data = data;
  }

  public String code() {
    return code;
  }

  public Object data() {
    return data;
  }
}
