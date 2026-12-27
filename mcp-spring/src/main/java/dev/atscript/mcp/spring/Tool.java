package dev.atscript.mcp.spring;

import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.ValidationError;
import dev.atscript.ValidationException;
import dev.atscript.db.RequestException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.util.ClassUtils;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.ErrorResponse;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

/** A method with {@link AtTool}: what an assistant learns about it, and its calls. */
final class Tool {
  private static final Logger LOG = LoggerFactory.getLogger(AtTool.class);

  /** The names every client accepts. */
  private static final Pattern NAME = Pattern.compile("[\\w.-]{1,128}");

  private static final Map<String, Object> NO_INPUT =
      Map.of("type", "object", "properties", Map.of(), "additionalProperties", false);

  /** All an assistant reads about an error of the app. */
  private static final String UNEXPECTED = "Internal error";

  private static final boolean SECURITY =
      ClassUtils.isPresent(
          "org.springframework.security.access.AccessDeniedException", Tool.class.getClassLoader());

  /**
   * What a call gives.
   *
   * @param data the result as a JSON object, or null
   */
  record Answer(List<String> texts, Object data, boolean error) {
    static Answer refused(String... texts) {
      return new Answer(List.of(texts), null, true);
    }
  }

  final AtTool told;
  final String name;
  private final HandlerMethod method;
  private final AtType<?> input;
  private final AtType<?> output;
  private final ToolAccess access;
  private final JsonMapper json;

  Tool(AtTool told, HandlerMethod method, ToolAccess access, JsonMapper json) {
    this.told = told;
    this.method = method;
    this.access = access;
    this.json = json;
    Method at = method.getMethod();
    name = told.value().isEmpty() ? at.getName() : told.value();
    if (!NAME.matcher(name).matches()) {
      throw wrong("\"" + name + "\" is no name for a tool: use 1 to 128 of A-Z a-z 0-9 _ - .");
    }
    AtType<?> found = null;
    for (Class<?> parameter : at.getParameterTypes()) {
      AtType<?> type = AtType.of(parameter);
      if (type == null && !gives(parameter)) {
        throw wrong(
            "a tool takes one generated record as its input"
                + (access == null ? "" : ", and may take a Grant")
                + ", but no " + parameter.getName());
      }
      if (type != null) {
        if (found != null) {
          throw wrong("a tool has one input: put both into one model");
        }
        found = type;
      }
    }
    input = found;
    if (input != null && !"object".equals(schema(input.node()).get("type"))) {
      throw wrong("the input of a tool is an object, " + input.node().id() + " is none");
    }
    output = AtModel.class.isAssignableFrom(at.getReturnType()) ? AtType.of(at.getReturnType()) : null;
    ReflectionUtils.makeAccessible(at);
  }

  private boolean gives(Class<?> parameter) {
    return access != null && access.gives(parameter);
  }

  private IllegalStateException wrong(String why) {
    return new IllegalStateException(method.getShortLogMessage() + ": " + why);
  }

  // ── What an assistant learns ──────────────────────────────────────────────

  String title() {
    return told.title().isEmpty() ? ofInput("meta.label") : told.title();
  }

  String description() {
    return told.description().isEmpty() ? ofInput("meta.description") : told.description();
  }

  private String ofInput(String annotation) {
    return input != null && input.node().meta(annotation) instanceof String text ? text : null;
  }

  Map<String, Object> inputSchema() {
    return input == null ? NO_INPUT : schema(input.node());
  }

  /** Null where the method returns no generated record: then nothing is promised. */
  Map<String, Object> outputSchema() {
    return output == null ? null : schema(output.node());
  }

  private static Map<String, Object> schema(AtNode type) {
    @SuppressWarnings("unchecked")
    Map<String, Object> out = (Map<String, Object>) withPrefixItems(type.toolSchema());
    return out;
  }

  /**
   * A tuple with its items in {@code prefixItems}, as JSON Schema has it since 2020: a client refuses
   * the whole tool for the older form. {@code maxItems} is there already and ends the list.
   */
  private static Object withPrefixItems(Object schema) {
    if (schema instanceof List<?> list) {
      return list.stream().map(Tool::withPrefixItems).toList();
    }
    if (!(schema instanceof Map<?, ?> object)) {
      return schema;
    }
    boolean tuple = object.get("items") instanceof List<?>;
    Map<String, Object> out = new LinkedHashMap<>();
    object.forEach(
        (key, value) -> {
          if (tuple && key.equals("items")) {
            out.put("prefixItems", withPrefixItems(value));
          } else if (!tuple || !key.equals("additionalItems")) {
            out.put((String) key, withPrefixItems(value));
          }
        });
    return out;
  }

  // ── A call ────────────────────────────────────────────────────────────────

  Answer call(Map<String, Object> arguments) {
    try {
      Object grant = access == null ? null : access.require(method);
      Class<?>[] parameters = method.getMethod().getParameterTypes();
      Object[] given = new Object[parameters.length];
      for (int i = 0; i < given.length; i++) {
        AtType<?> type = AtType.of(parameters[i]);
        given[i] = type == null ? grant : type.parse(arguments == null ? Map.of() : arguments);
      }
      HandlerMethod now = method.createWithResolvedBean();
      return answer(now.getMethod().invoke(now.getBean(), given));
    } catch (InvocationTargetException e) {
      return failed(e.getTargetException());
    } catch (Exception | LinkageError e) {
      return failed(e);
    }
  }

  private Answer answer(Object result) {
    if (result == null) {
      if (output != null) {
        // (the assistant was told that there is always one)
        LOG.error("The tool \"{}\" returned null, not {}", name, output.node().id());
        return Answer.refused(UNEXPECTED);
      }
      return new Answer(List.of(""), null, false);
    }
    if (result instanceof String text) {
      return new Answer(List.of(text), null, false);
    }
    Object data = json.convertValue(result, Object.class);
    if (output != null) {
      List<ValidationError> errors = output.validator().validate(data);
      if (!errors.isEmpty()) {
        // (the values may be private)
        LOG.error(
            "The result of the tool \"{}\" does not fit {}: {}",
            name, output.node().id(), errors.stream().map(ValidationError::path).toList());
        return Answer.refused(UNEXPECTED);
      }
    }
    return new Answer(
        List.of(json.writeValueAsString(data)), data instanceof Map<?, ?> ? data : null, false);
  }

  private Answer failed(Throwable error) {
    List<String> texts = expected(error);
    if (texts == null) {
      LOG.error("Uncaught error in the tool \"{}\"", name, error);
      return Answer.refused(UNEXPECTED);
    }
    return new Answer(texts, null, true);
  }

  /** What an assistant may read about an error; null for one that nobody expected. */
  private List<String> expected(Throwable error) {
    if (error instanceof ToolException told) {
      List<String> out = new ArrayList<>(List.of(coded(told.code(), told.getMessage())));
      if (told.data() != null) {
        out.add(json.writeValueAsString(told.data()));
      }
      return out;
    }
    if (error instanceof ValidationException invalid) {
      return List.of(lines(invalid.errors()));
    }
    if (error instanceof RequestException refused && refused.status() < 500) {
      return List.of(coded((String) refused.body().get("code"), refused.getMessage()));
    }
    if (error instanceof ErrorResponse response && response.getStatusCode().is4xxClientError()) {
      String detail = response.getBody().getDetail();
      return List.of(detail == null ? String.valueOf(response.getBody().getTitle()) : detail);
    }
    return SECURITY && Denied.is(error) ? List.of("Access denied") : null;
  }

  private static String lines(List<ValidationError> errors) {
    List<String> out = new ArrayList<>();
    for (ValidationError error : errors) {
      out.add(error.path().isEmpty() ? error.message() : error.path() + ": " + error.message());
    }
    return String.join("\n", out);
  }

  private static String coded(String code, String message) {
    return code == null ? message : code + ": " + message;
  }

  /** (an app need not have Spring Security) */
  private static final class Denied {
    static boolean is(Throwable error) {
      return error instanceof AccessDeniedException;
    }
  }
}
