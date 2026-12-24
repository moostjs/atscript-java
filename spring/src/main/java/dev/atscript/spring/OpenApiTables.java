package dev.atscript.spring;

import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.JsonSchemas;
import dev.atscript.db.AtTable;
import dev.atscript.db.TableSchemas;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import org.springdoc.core.customizers.GlobalOpenApiCustomizer;
import org.springdoc.core.customizers.GlobalOperationComponentsCustomizer;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.util.StringUtils;
import org.springframework.web.method.HandlerMethod;

/**
 * Describes the endpoints of tables in the OpenAPI document of the app: they take and return JSON as
 * it is, so their Java signatures say nothing about it.
 */
final class OpenApiTables implements GlobalOperationComponentsCustomizer, GlobalOpenApiCustomizer {
  private static final String JSON = "application/json";
  private static final String ERROR = "Atscript.Error";

  /** Holds the id of an operation described here, until the document is complete. */
  private static final String OURS = "x-atscript";

  /** In place of an id: the table does not have the operation. */
  private static final String NONE = "";

  private static final String CONDITIONS =
      "Any other parameter is a condition on a field: `level=gold`, `visits>3`, `name~=/^A/i`,"
          + " `level{gold,basic}`; `&` is and, `^` is or, `!(…)` is not.";

  private static final String BY_VALUE = "By the value of a key of one field.";
  private static final String BY_FIELDS = "By the fields of a key: the primary one, or a unique index.";

  private static final List<Class<?>> CONTROLLERS =
      List.of(AtReadOnlyTableController.class, AtTableController.class, AtListController.class);

  private final OpenApiSchemas schemas;

  OpenApiTables(OpenApiSchemas schemas) {
    this.schemas = schemas;
  }

  @Override
  public Operation customize(Operation operation, HandlerMethod handler) {
    return operation;
  }

  @Override
  public Operation customize(Operation operation, Components components, HandlerMethod handler) {
    Of of;
    if (AtReadOnlyTableController.class.isAssignableFrom(handler.getBeanType())) {
      AtReadOnlyTableController<?> controller =
          AtReadOnlyTableController.of(handler.createWithResolvedBean().getBean());
      TableSchemas made = TableSchemas.of(controller.table());
      if (made == null) {
        return operation;
      }
      of =
          new Of(
              operation, components, controller.facts(), controller.table(), made.models(),
              made::definitions, made::row, made::input, made::patch);
    } else if (AtListController.class.isAssignableFrom(handler.getBeanType())) {
      AtNode type = AtListController.of(handler.createWithResolvedBean().getBean()).type();
      if (type.schemas() == null) {
        return operation;
      }
      Map<String, Object> row = type.jsonSchemaReference();
      of =
          new Of(
              operation, components, null, null, type.schemas(),
              () -> type.schemas().reached(row), () -> row, null, null);
    } else {
      return operation;
    }
    AtAction action = handler.getMethodAnnotation(AtAction.class);
    if (action != null) {
      of.action(handler, action);
    } else if (CONTROLLERS.contains(handler.getMethod().getDeclaringClass())) {
      of.endpoint(handler);
    }
    return operation;
  }

  @Override
  public void customise(OpenAPI document) {
    Paths paths = document.getPaths();
    if (paths == null) {
      return;
    }
    Set<String> ids = new HashSet<>();
    paths.forEach(
        (path, item) ->
            item.readOperationsMap()
                .forEach(
                    (method, operation) -> {
                      Object ours =
                          operation.getExtensions() == null
                              ? null
                              : operation.getExtensions().remove(OURS);
                      if (ours == null) {
                        return;
                      }
                      if (operation.getExtensions().isEmpty()) {
                        operation.setExtensions(null);
                      }
                      // (writes are served with a slash at the end too)
                      if (ours.equals(NONE)
                          || path.endsWith("/")
                              && paths.containsKey(path.substring(0, path.length() - 1))) {
                        item.operation(method, null);
                        return;
                      }
                      String id = (String) ours;
                      for (int i = 1; !ids.add(id); i++) {
                        id = ours + "_" + i;
                      }
                      operation.setOperationId(id);
                    }));
    paths.values().removeIf(path -> path.readOperations().isEmpty());
  }

  // ── Schemas ───────────────────────────────────────────────────────────────

  private static Schema<?> type(String type) {
    return new JsonSchema().typesItem(type);
  }

  private static Schema<?> list(Schema<?> of) {
    return type("array").items(of);
  }

  /** {@code fields} are names, each with its schema. */
  private static Schema<?> object(Object... fields) {
    Schema<?> out = type("object");
    for (int i = 0; i < fields.length; i += 2) {
      out.addProperty((String) fields[i], (Schema<?>) fields[i + 1]);
    }
    return out;
  }

  private static Schema<?> either(Schema<?>... of) {
    Schema<?> out = new JsonSchema();
    for (Schema<?> one : of) {
      out.addOneOfItem(one);
    }
    return out;
  }

  /**
   * One operation of a table or a list. {@code facts} is what {@code /meta} tells of a table to a
   * client that may see and do everything; a list has none, and no {@code table}.
   */
  private final class Of {
    private final Operation operation;
    private final Components components;
    private final Map<String, Object> facts;
    private final AtTable table;
    private final JsonSchemas models;
    private final Supplier<Map<String, Object>> definitions;
    private final Supplier<Map<String, Object>> row;
    private final Supplier<Map<String, Object>> input;
    private final Supplier<Map<String, Object>> patch;

    Of(
        Operation operation,
        Components components,
        Map<String, Object> facts,
        AtTable table,
        JsonSchemas models,
        Supplier<Map<String, Object>> definitions,
        Supplier<Map<String, Object>> row,
        Supplier<Map<String, Object>> input,
        Supplier<Map<String, Object>> patch) {
      this.operation = operation;
      this.components = components;
      this.facts = facts;
      this.table = table;
      this.models = models;
      this.definitions = definitions;
      this.row = row;
      this.input = input;
      this.patch = patch;
    }

    private Schema<?> schema(Supplier<Map<String, Object>> of) {
      Map<String, Object> schema = of.get();
      return schemas.of(schema, models, definitions.get(), components::addSchemas);
    }

    /** Whether the table has it: an operation, by the name {@code /meta} gives it. */
    private boolean offers(String operation) {
      return ((Map<?, ?>) facts.get("crud")).containsKey(operation);
    }

    private boolean is(String fact) {
      return facts != null && Boolean.TRUE.equals(facts.get(fact));
    }

    private boolean hasActions() {
      return !((List<?>) facts.get("actions")).isEmpty();
    }

    private boolean has(Method method) {
      return switch (method.getName()) {
        case "query", "pages", "meta" -> true;
        // (a list has no facts)
        case "one" -> facts == null || offers("one");
        case "geo", "insert", "replace", "update", "remove" -> offers(method.getName());
        case "removeByKey" -> offers("remove");
        case "form", "actions" -> hasActions();
        // (the actions of other tables are described there)
        default -> false;
      };
    }

    void endpoint(HandlerMethod handler) {
      Method method = handler.getMethod();
      if (!has(method)) {
        operation.addExtension(OURS, NONE);
        return;
      }
      String controller = handler.getBeanType().getSimpleName();
      // (which row it is, is in the path or in the query)
      boolean byId = method.getParameters()[0].getType() == String.class;
      boolean alternative = byId && List.of("one", "actions").contains(method.getName());
      operation.addExtension(
          OURS,
          StringUtils.uncapitalize(controller.replaceFirst("(?<=.)Controller$", ""))
              + StringUtils.capitalize(method.getName())
              + (alternative ? "ById" : ""));
      switch (method.getName()) {
        case "query" -> {
          says(
              "Reads rows",
              (table == null
                      ? "All rows that meet the conditions. "
                      : "All rows that meet the conditions, or totals of them. ")
                  + CONDITIONS);
          reading();
          number("$limit", "The most rows to return.");
          number("$skip", "How many rows to leave out first.");
          if (table != null) {
            text(
                "$groupBy", "Fields to make totals by: `$select=level,sum(spent)&$groupBy=level`.");
            text("$having", "Conditions on the totals.");
            flag("$count", "Answers with the number of rows only, as plain text.");
          }
          answers("200", "The rows", list(schema(row)));
        }
        case "pages" -> {
          says("Reads a page of rows", "One page, and how many there are. " + CONDITIONS);
          reading();
          number("$page", "Which page, from 1.");
          number("$size", "How many rows a page has.");
          answers(
              "200",
              "The page",
              object(
                  "data", list(schema(row)),
                  "page", type("integer"),
                  "itemsPerPage", type("integer"),
                  "pages", type("integer"),
                  "count", type("integer")));
        }
        case "geo" -> {
          says(
              "Reads the rows around a point",
              "The nearest first, each with its `$distance` in meters. " + CONDITIONS);
          text("$center", "The point: `<longitude>,<latitude>`.").setRequired(true);
          number("$maxDistance", "In meters.");
          number("$minDistance", "In meters.");
          reading();
          answers("200", "The rows", list(schema(row)));
        }
        case "one" -> {
          says("Reads one row", byId ? BY_VALUE : BY_FIELDS);
          if (!byId) {
            keyed();
          }
          chosen();
          answers("200", "The row", schema(row));
          error("404", "There is no such row");
        }
        case "insert" -> {
          says("Inserts rows", "One row, or a list of them: all are stored, or none.");
          text("$onConflict", "`ignore` leaves out rows whose key is taken; `error` is the default.");
          Schema<?> row = schema(input);
          takes(either(row, list(row)));
          Schema<?> id = new JsonSchema().description("The key of the row");
          answers(
              "201",
              "The keys of the rows",
              either(
                  object("insertedId", id),
                  object("insertedCount", type("integer"), "insertedIds", list(id))));
          error("409", "A key is taken");
        }
        case "replace" -> {
          says("Replaces rows", "Each takes the place of the row with its key: " + key() + ".");
          Schema<?> row = schema(input);
          takes(either(row, list(row)));
          changed();
        }
        case "update" -> {
          says(
              "Changes rows",
              "Each is a patch for the row with its key: "
                  + key()
                  + ". Only the fields it names are changed.");
          Schema<?> change = schema(patch);
          takes(either(change, list(change)));
          changed();
        }
        case "remove", "removeByKey" -> {
          says("Removes a row", byId ? BY_VALUE : BY_FIELDS);
          if (!byId) {
            keyed();
          }
          answers("200", "It is gone", object("deletedCount", type("integer")));
          error("404", "There is no such row");
          error("409", "Other rows refer to it");
        }
        case "meta" -> {
          says("Describes the table", "Its fields, relations and actions, for Atscript clients.");
          answers("200", "The description", type("object"));
        }
        case "form" -> {
          says("The type of a form", "What an action asks for, for Atscript clients.");
          answers("200", "The type", type("object"));
        }
        case "actions" -> {
          says("The actions a row can have now", byId ? BY_VALUE : BY_FIELDS);
          if (!byId) {
            keyed();
          }
          answers(
              "200",
              "Their names, and why others cannot be run",
              object(
                  "actions", list(type("string")),
                  "disabledReasons", type("object")));
        }
        default -> {}
      }
      error("400", "The request is not valid");
    }

    void action(HandlerMethod handler, AtAction action) {
      operation.setSummary(action.label());
      if (!action.description().isEmpty()) {
        operation.setDescription(action.description());
      }
      Schema<?> body = type("object");
      List<String> required = new ArrayList<>();
      List<String> own = own(handler);
      if (operation.getParameters() != null) {
        operation.getParameters().removeIf(parameter -> own.contains(parameter.getName()));
      }
      for (java.lang.reflect.Parameter parameter : handler.getMethod().getParameters()) {
        ControllerActions.Kind kind = ControllerActions.Kind.of(parameter);
        if (kind == null) {
          continue;
        }
        switch (kind) {
          case ID, ROW -> body.addProperty("ids", id());
          case IDS, ROWS, TARGET -> body.addProperty("ids", list(id()));
          case INPUT -> {
            AtNode form = AtType.of(parameter.getType()).node();
            if (form.schemas() != null) {
              Map<String, Object> schema = form.jsonSchemaReference();
              body.addProperty(
                  "input",
                  schemas.of(
                      schema, form.schemas(), form.schemas().reached(schema),
                      components::addSchemas));
              required.add("input");
            }
          }
          case RUN -> {}
        }
      }
      if (body.getProperties() != null) {
        if (body.getProperties().containsKey("ids") && !action.queryTarget()) {
          required.add("ids");
        }
        if (action.queryTarget()) {
          body.addProperty(
              "query",
              type("object").description("In place of `ids`: the rows a query finds."));
        }
        body.setRequired(required);
        takes(body);
      }
      error("400", "The request is not valid");
      if (body.getProperties() != null && body.getProperties().containsKey("ids")) {
        error("404", "There is no such row");
        error("409", "The action cannot be run on the row now");
      }
    }

    /** The names of the parameters that are the action's own, which are no part of the request. */
    private static List<String> own(HandlerMethod handler) {
      String[] names = new DefaultParameterNameDiscoverer().getParameterNames(handler.getMethod());
      java.lang.reflect.Parameter[] parameters = handler.getMethod().getParameters();
      List<String> out = new ArrayList<>();
      for (int i = 0; i < parameters.length; i++) {
        if (ControllerActions.Kind.of(parameters[i]) != null) {
          out.add(names == null ? parameters[i].getName() : names[i]);
        }
      }
      return out;
    }

    private String key() {
      return String.join(", ", table.preferredId());
    }

    /** The fields that say which row it is. */
    private Map<String, Schema<?>> keys() {
      String name = ((String) row.get().get("$ref")).substring("#/$defs/".length());
      Map<?, ?> fields = (Map<?, ?>) ((Map<?, ?>) definitions.get().get(name)).get("properties");
      Map<String, Schema<?>> out = new LinkedHashMap<>();
      for (String field : table.preferredId()) {
        if (fields.get(field) instanceof Map<?, ?> schema) {
          @SuppressWarnings("unchecked")
          Map<String, Object> known = (Map<String, Object>) schema;
          out.put(field, schema(() -> known));
        }
      }
      return out;
    }

    private Schema<?> id() {
      Schema<?> out = type("object");
      keys()
          .forEach(
              (field, schema) -> {
                out.addProperty(field, schema);
                out.addRequiredItem(field);
              });
      return out;
    }

    private void keyed() {
      if (table != null) {
        keys().forEach((field, schema) -> parameter(field, null, schema));
      }
    }

    // ── Parts of an operation ───────────────────────────────────────────────

    private void says(String summary, String description) {
      operation.setSummary(summary);
      operation.setDescription(description);
    }

    private void chosen() {
      text("$select", "Fields to return, separated by commas; `-field` leaves one out.");
      if (table == null) {
        return;
      }
      if (!table.relations().isEmpty()) {
        text(
            "$with",
            "Related rows to return as well: "
                + String.join(", ", table.relations().stream().map(AtTable.Relation::name).toList())
                + ". With conditions and controls of their own in parentheses: `$with=name($limit=5)`.");
      }
      if (hasActions()) {
        flag("$actions", "Adds the names of the actions each row can have.");
      }
    }

    private void reading() {
      chosen();
      text("$sort", "Fields to sort by, separated by commas; `-field` is descending.");
      if (table == null || is("searchable") || is("vectorSearchable")) {
        text("$search", "Words to look for.");
      }
    }

    private Parameter text(String name, String description) {
      return parameter(name, description, type("string"));
    }

    private void number(String name, String description) {
      parameter(name, description, type("integer"));
    }

    private void flag(String name, String description) {
      parameter(name, description, type("boolean"));
    }

    private Parameter parameter(String name, String description, Schema<?> schema) {
      Parameter out =
          new Parameter().in("query").name(name).description(description).schema(schema);
      operation.addParametersItem(out);
      return out;
    }

    private void takes(Schema<?> body) {
      operation.setRequestBody(new RequestBody().required(true).content(json(body)));
    }

    private void changed() {
      answers(
          "200",
          "How many rows were found, and changed",
          object("matchedCount", type("integer"), "modifiedCount", type("integer")));
      error("409", "A key is taken, or the row was changed since it was read");
    }

    private void answers(String status, String description, Schema<?> body) {
      ApiResponses responses = new ApiResponses();
      responses.addApiResponse(status, new ApiResponse().description(description).content(json(body)));
      operation.setResponses(responses);
    }

    private void error(String status, String description) {
      if (components.getSchemas() == null || !components.getSchemas().containsKey(ERROR)) {
        components.addSchemas(
            ERROR,
            object(
                "statusCode", type("integer"),
                "message", type("string"),
                "code", type("string"),
                "errors",
                    list(
                        object(
                            "path", type("string"),
                            "message", type("string"),
                            "code", type("string"),
                            "params", type("object")))));
      }
      operation
          .getResponses()
          .addApiResponse(
              status,
              new ApiResponse()
                  .description(description)
                  .content(json(new JsonSchema().$ref("#/components/schemas/" + ERROR))));
    }

    private static Content json(Schema<?> schema) {
      return new Content().addMediaType(JSON, new MediaType().schema(schema));
    }
  }
}
