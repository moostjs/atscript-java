package dev.atscript.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** A request that is refused, with the status and the JSON body its client gets. */
public final class RequestException extends RuntimeException {
  private static final long serialVersionUID = 1;

  private static final String IN = " (in \"";

  static final String OUT_OF_RANGE = "Numeric value out of range";

  /** How many reasons a message about several rows names. */
  private static final int MAX_REASONS = 3;

  private final int status;
  private final transient Map<String, Object> body;

  /** The message in a language, where it is not known by a code; else null. */
  private final transient Function<Translation, String> text;

  private RequestException(int status, String message, Map<String, Object> body) {
    this(status, message, body, null, null);
  }

  private RequestException(
      int status, String message, Map<String, Object> body, Throwable cause) {
    this(status, message, body, cause, null);
  }

  private RequestException(
      int status,
      String message,
      Map<String, Object> body,
      Throwable cause,
      Function<Translation, String> text) {
    // (an answer, not a fault: no stack trace)
    super(message, cause, false, false);
    this.status = status;
    this.body = body;
    this.text = text;
  }

  public int status() {
    return status;
  }

  public Map<String, Object> body() {
    return body;
  }

  /** The body in a language; as it is written where {@code translation} is null. */
  public Map<String, Object> body(Translation translation) {
    if (translation == null) {
      return body;
    }
    return translation.error(text == null ? body : saying(body, text.apply(translation)));
  }

  private static Map<String, Object> saying(Map<String, Object> body, String message) {
    Map<String, Object> out = new LinkedHashMap<>(body);
    out.put("message", message);
    Map<String, Object> entry = new LinkedHashMap<>(Values.object(((List<?>) body.get("errors")).get(0)));
    entry.put("message", message);
    out.put("errors", List.of(entry));
    return out;
  }

  /**
   * A 400 about one field or control. {@code code} is what programs and translators read; {@code
   * params} are the values the message names, or null.
   */
  public static RequestException badRequest(
      String path, String message, String code, Map<String, Object> params) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("path", path);
    entry.put("message", message);
    entry.put("code", code);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("statusCode", 400);
    body.put("code", code);
    if (params != null) {
      entry.put("params", params);
      body.put("params", params);
    }
    body.put("errors", List.of(entry));
    body.put("error", "Bad Request");
    return new RequestException(400, message, body);
  }

  /** A 401: it is not known who asks. */
  public static RequestException unauthorized(String message, String code) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("code", code);
    body.put("statusCode", 401);
    body.put("error", "Unauthorized");
    return new RequestException(401, message, body);
  }

  /** A 403. {@code code} and {@code params} as for {@link #badRequest}. */
  public static RequestException forbidden(
      String message, String code, Map<String, Object> params) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    if (code != null) {
      body.put("code", code);
    }
    if (params != null) {
      body.put("params", params);
    }
    body.put("statusCode", 403);
    body.put("error", "Forbidden");
    return new RequestException(403, message, body);
  }

  /** A 400 about several things: entries of {@code path}, {@code message} and perhaps {@code code}. */
  static RequestException invalidQuery(List<Map<String, Object>> issues) {
    List<Map<String, Object>> errors = new ArrayList<>();
    for (Map<String, Object> issue : issues) {
      String code = (String) issue.getOrDefault("code", "INVALID_QUERY");
      errors.add(entry((String) issue.get("path"), (String) issue.get("message"), code, null));
    }
    return of(
        400, "Bad Request", (String) errors.get(0).get("message"), "INVALID_QUERY", errors);
  }

  /** One entry of the {@code errors} of a body. */
  static Map<String, Object> entry(
      String path, String message, String code, Map<String, Object> params) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("path", path);
    entry.put("message", message);
    if (code != null) {
      entry.put("code", code);
    }
    if (params != null) {
      entry.put("params", params);
    }
    return entry;
  }

  /**
   * Any other refusal.
   *
   * @param reason the name of the status, as {@code Conflict}
   * @param more what else the client is told, by name
   */
  public static RequestException refused(
      int status, String reason, String message, String code, Map<String, Object> more) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("code", code);
    body.putAll(more);
    body.put("statusCode", status);
    body.put("error", reason);
    return new RequestException(status, message, body);
  }

  /**
   * A refusal of one field, with a message put together from others: {@code text} gives it in a language.
   *
   * @param more what else the client is told, by name
   */
  public static RequestException refusedField(
      int status, String reason, String path, String message, String code, Map<String, Object> more,
      Function<Translation, String> text) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("path", path);
    entry.put("message", message);
    entry.put("code", code);
    entry.put("custom", true);
    Map<String, Object> all = new LinkedHashMap<>(more);
    all.put("errors", List.of(entry));
    Map<String, Object> body = refused(status, reason, message, code, all).body;
    return new RequestException(status, message, body, null, text);
  }

  /** An answer about entries of a kind of their own under a code for all. */
  static RequestException of(
      int status, String reason, String message, String code, List<Map<String, Object>> errors) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("statusCode", status);
    body.put("code", code);
    body.put("errors", errors);
    body.put("error", reason);
    return new RequestException(status, message, body);
  }

  static RequestException conflict(String code, List<Map<String, Object>> errors) {
    return of(409, "Conflict", (String) errors.get(0).get("message"), code, errors);
  }

  /** The database is busy with other writes: the same request may succeed later. */
  static RequestException busy(String code, String message) {
    return of(
        503, "Service Unavailable", message, code, List.of(entry("", message, null, null)));
  }

  /** A sealed value that cannot be read or changed as asked. */
  static RequestException sealing(String path, String message, String code) {
    return of(400, "Bad Request", message, code, List.of(entry(path, message, null, null)));
  }

  /**
   * A stored value that cannot be opened: a fault of the server, not of the request.
   *
   * @param told all a client learns; the rest is for the log
   */
  static RequestException unreadable(String message, String told, String code) {
    Map<String, Object> body =
        of(500, "Internal Server Error", told, code, List.of(entry("", told, code, null))).body();
    return new RequestException(500, message, body);
  }

  /**
   * A trigger, a CHECK or a validator of the database refused the write. The client learns no more
   * than that; what the database said is the message, for the application and the log.
   */
  static RequestException rule(String message, Throwable cause) {
    String told = "A rule of the database refused the write";
    Map<String, Object> body =
        conflict("RULE_VIOLATION", List.of(entry("", told, "RULE_VIOLATION", null))).body();
    return new RequestException(409, message, body, cause);
  }

  /** There is no such place to look things up in. */
  static RequestException badIndex(String path, String message) {
    return of(
        400, "Bad Request", message, "GEO_INDEX_MISSING", List.of(entry(path, message, null, null)));
  }

  /** The database lacks what finds places. */
  static RequestException noPlaces(String message) {
    return of(400, "Bad Request", message, "GEO_NOT_SUPPORTED", List.of(entry("", message, null, null)));
  }

  /** The database cannot do what was rightly asked. */
  static RequestException unavailable(String path, String message, String code) {
    return of(
        501, "Not Implemented", message, code, List.of(entry(path, message, null, null)));
  }

  static RequestException unsupported(String path, String message) {
    return badRequest(path, message, "NOT_SUPPORTED", null);
  }

  /** The rows of the table are inserted and read, and no more. */
  static RequestException insertOnly(String message, String path) {
    return of(
        400, "Bad Request", message, "INSERT_ONLY",
        List.of(entry(path, message, "INSERT_ONLY", null)));
  }

  /** Something else is stored under the name of the table. What it is only the log tells. */
  static RequestException schemaMismatch() {
    String message = "The stored data does not match this data source";
    return of(
        500, "Internal Server Error", message, "SCHEMA_MISMATCH",
        List.of(entry("", message, "SCHEMA_MISMATCH", null)));
  }

  /**
   * Nobody said whose rows are meant, or what was said is no owner: a fault of the server, not of the
   * request.
   *
   * @param message what is wrong, for the log only
   */
  static RequestException noOwner(String code, String message) {
    return unreadable(
        message,
        code.equals("OWNER_MISSING")
            ? "The owner of the data is not known"
            : "The owner of the data is not valid",
        code);
  }

  /** A row that is said to belong to somebody else than the rows that may be written. */
  static RequestException otherOwner(String at, String path) {
    return mismatch(
        at + path, "\"" + path + "\" names another owner than the one these rows belong to");
  }

  /** A row whose owner is none that rows could be asked for by. */
  static RequestException nobody(String at, String path) {
    return mismatch(
        at + path,
        "\"" + path + "\" names no owner: it is empty, has blanks around it or is no valid"
            + " Unicode");
  }

  private static RequestException mismatch(String path, String message) {
    return of(
        400, "Bad Request", message, "OWNER_MISMATCH",
        List.of(entry(path, message, "OWNER_MISMATCH", null)));
  }

  static RequestException versionWrite(String field) {
    String message =
        "Cannot write to version column \"" + field + "\" directly; omit it from the payload or use"
            + " $cas for conflict detection";
    return of(
        400, "Bad Request", message, "VERSION_COLUMN_WRITE",
        List.of(entry(field, message, null, null)));
  }

  /** A link to a row that is not there. */
  static RequestException missingTarget(String path, String message) {
    return of(
        400, "Bad Request", message, "FK_VIOLATION", List.of(entry(path, message, null, null)));
  }

  /** Deeper than any request may go. */
  static RequestException beyondDepth(String path, int limit) {
    String message =
        "Nested data in '" + path + "' exceeds maxDepth (" + limit
            + "). Increase maxDepth or strip nested data before writing.";
    return of(
        400, "Bad Request", message, "DEPTH_EXCEEDED", List.of(entry(path, message, null, null)));
  }

  /** A path told from the row that holds the related row it is in. */
  static String below(String relation, Object path) {
    return "".equals(path) ? relation : relation + "." + path;
  }

  /** The refusal of a related row, told from the row that holds it. (A rule names no row.) */
  RequestException below(String relation) {
    if (getCause() != null || !(body.get("errors") instanceof List<?> errors)) {
      return this;
    }
    List<Map<String, Object>> told = new ArrayList<>();
    for (Object error : errors) {
      Map<String, Object> entry = new LinkedHashMap<>(Values.object(error));
      entry.put("path", below(relation, entry.get("path")));
      if (entry.get("params") instanceof Map<?, ?> params
          && params.get("fields") instanceof List<?> fields) {
        Map<String, Object> own = new LinkedHashMap<>(Values.object(params));
        own.put("fields", fields.stream().map(field -> relation + "." + field).toList());
        entry.put("params", own);
      }
      told.add(entry);
    }
    Map<String, Object> out = new LinkedHashMap<>(body);
    out.put("errors", told);
    return new RequestException(status, getMessage(), out);
  }

  static RequestException tooDeep(String path, int limit, int depth) {
    String at = path.replaceAll("\\.(\\d+)", "[$1]");
    String message =
        "Nested write depth " + depth + " exceeds declared @db.depth.limit " + limit + " at '" + at
            + "'";
    return of(
        400, "Bad Request", message, "DEPTH_EXCEEDED", List.of(entry(at, message, null, null)));
  }

  /** The row is not the one the client read: {@code current} is its version now. */
  static RequestException versionMismatch(Object current) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", "version_mismatch");
    body.put("statusCode", 409);
    body.put("code", "VERSION_MISMATCH");
    body.put("params", Map.of("currentVersion", current));
    body.put("kind", "version_mismatch");
    body.put("currentVersion", current);
    body.put("error", "Conflict");
    return new RequestException(409, "version_mismatch", body);
  }

  static RequestException invalidQuery(String path, String message) {
    return badRequest(path, message, "INVALID_QUERY", null);
  }

  /** A field that does not exist or that the caller may not see: the two answer alike. */
  public static RequestException unknownField(String path) {
    return badRequest(
        path, "Unknown field \"" + path + "\"", "UNKNOWN_FIELD", Map.of("field", path));
  }

  /** {@code known} are the relations the caller may see. */
  static RequestException unknownRelation(String name, List<String> known) {
    String message = "Unknown relation \"" + name + "\"";
    String all =
        message + " in $with. Available relations: "
            + (known.isEmpty() ? "(none)" : String.join(", ", known));
    RequestException out =
        badRequest("$with", message, "UNKNOWN_RELATION", Map.of("relation", name));
    out.body.put("message", all);
    return out;
  }

  /** A part of a query on related rows that their table cannot answer. */
  static RequestException invalidPart(
      String path, String message, String code, Map<String, Object> params) {
    return of(
        400, "Bad Request", message, "INVALID_QUERY", List.of(entry(path, message, code, params)));
  }

  /** The refusal of a condition on related rows, told from the row they are related to. */
  RequestException inside(String relation) {
    Map<?, ?> error = (Map<?, ?>) ((List<?>) body.get("errors")).get(0);
    Map<String, Object> entry = new LinkedHashMap<>();
    error.forEach((key, value) -> entry.put((String) key, value));
    entry.put("path", relation + "." + entry.get("path"));
    // (a relation in another one is told by its whole path)
    String told = entry.get("message") + IN;
    String message = (String) body.get("message");
    String at =
        message.startsWith(told)
            ? relation + "." + message.substring(told.length())
            : relation + "\")";
    return of(400, "Bad Request", told + at, "INVALID_QUERY", List.of(entry));
  }

  /** A control the rules refused. Its text is translated as it is, so it has no code on top. */
  static RequestException badControl(String path, String message) {
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("path", path);
    entry.put("message", message);
    entry.put("code", "INVALID_QUERY");
    entry.put("custom", true);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("statusCode", 400);
    body.put("errors", List.of(entry));
    body.put("error", "Bad Request");
    return new RequestException(400, message, body);
  }

  static RequestException duplicateKey(String key) {
    return invalidQuery(key, "Duplicate key \"" + key + "\"");
  }

  /** Ids of rows that are none; {@code errors} are entries, which get their code here. */
  static RequestException badIds(List<Map<String, Object>> errors) {
    errors.forEach(error -> error.put("code", "INVALID_QUERY"));
    Map<String, Object> first = errors.get(0);
    String message =
        "".equals(first.get("path"))
            ? (String) first.get("message")
            : first.get("path") + ": " + first.get("message");
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("statusCode", 400);
    body.put("code", "INVALID_QUERY");
    body.put("errors", errors);
    body.put("error", "Bad Request");
    return new RequestException(400, message, body);
  }

  static RequestException forbiddenAction(String action) {
    String message = "Action \"" + action + "\" is not allowed";
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", message);
    body.put("statusCode", 403);
    body.put("code", "ACTION_FORBIDDEN");
    body.put("params", Map.of("action", action));
    body.put("error", "Forbidden");
    return new RequestException(403, message, body);
  }

  /** The row an action was asked for cannot have it now. */
  static RequestException refusedRow(String action, Map<String, Object> id, String reason) {
    return refusal(
        action,
        reason.isEmpty() ? "Action \"" + action + "\" is disabled for this row" : reason,
        "id",
        id,
        reason,
        null);
  }

  /** Some of the rows cannot; {@code reasons} has a text for each, null or empty for none. */
  static RequestException refusedRows(
      String action, List<Map<String, Object>> ids, List<String> reasons) {
    List<String> told = new ArrayList<>();
    reasons.forEach(reason -> told.add(reason == null || reason.isEmpty() ? null : reason));
    List<String> distinct = told.stream().filter(Objects::nonNull).distinct().toList();
    String shared = distinct.size() == 1 && !told.contains(null) ? distinct.get(0) : null;
    String message = shared;
    if (shared == null) {
      int more = distinct.size() - MAX_REASONS;
      message =
          "Action \"" + action + "\" is disabled for " + ids.size() + " of the selected rows"
              + (distinct.isEmpty() ? "" : ": ")
              + distinct.stream().limit(MAX_REASONS).collect(Collectors.joining("; "))
              + (more > 0 ? " (+" + more + " more)" : "");
    }
    return refusal(action, message, "ids", ids, shared, distinct.isEmpty() ? null : told);
  }

  private static RequestException refusal(
      String action, String message, String key, Object ids, String shared, List<String> reasons) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", "ActionDisabledError");
    body.put("message", message);
    body.put("statusCode", 409);
    body.put("action", action);
    body.put(key, ids);
    if (shared != null && !shared.isEmpty()) {
      body.put("reason", shared);
    }
    if (reasons != null) {
      body.put("reasons", reasons);
    }
    // (the text of a body with a code is translated by it: a reason would be lost)
    if (!body.containsKey("reason") && reasons == null) {
      body.put("code", "ACTION_DISABLED");
      body.put("params", Map.of("action", action));
    }
    body.put("error", "Conflict");
    return new RequestException(409, message, body);
  }

  /** A query for the rows of an action that cannot be used; {@code extra} is a number it tells. */
  static RequestException badTarget(
      String action, String code, String message, Map<String, Object> extra) {
    boolean changed = code.equals("TARGET_CHANGED");
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("name", "ActionTargetError");
    body.put("message", message);
    body.put("statusCode", changed ? 409 : 400);
    body.put("code", code);
    body.put("action", action);
    body.putAll(extra);
    body.put("error", changed ? "Conflict" : "Bad Request");
    return new RequestException(changed ? 409 : 400, message, body);
  }

  /** The row does not exist, or is not the caller's to see: the two answer alike. */
  public static RequestException notFound() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("message", "Not found");
    body.put("code", "NOT_FOUND");
    body.put("statusCode", 404);
    body.put("error", "Not Found");
    return new RequestException(404, "Not found", body);
  }
}
