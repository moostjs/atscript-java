package dev.atscript.spring;

import dev.atscript.AtNode;
import dev.atscript.AtType;
import dev.atscript.JsonSchemas;
import io.swagger.v3.core.converter.AnnotatedType;
import io.swagger.v3.core.converter.ModelConverter;
import io.swagger.v3.core.converter.ModelConverterContext;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.core.util.Json31;
import io.swagger.v3.oas.models.media.JsonSchema;
import io.swagger.v3.oas.models.media.Schema;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * The JSON Schemas of the models as components of an OpenAPI document. A generated class that an
 * endpoint takes or returns is described by the schema of its Atscript type.
 */
final class OpenApiSchemas implements ModelConverter {
  private static final String DEFINITIONS = "#/$defs/";
  private static final String COMPONENTS = "#/components/schemas/";

  /** The names given, by the models they are of: two packages of models may have the same ones. */
  private final Map<JsonSchemas, Map<String, String>> names = new HashMap<>();

  private final Map<String, JsonSchemas> taken = new HashMap<>();

  @Override
  public boolean isOpenapi31() {
    return true;
  }

  @Override
  public Schema<?> resolve(
      AnnotatedType type, ModelConverterContext context, Iterator<ModelConverter> chain) {
    Class<?> raw =
        type.getType() == null
            ? null
            : Json.mapper().constructType(type.getType()).getRawClass();
    if (raw == AtNode.class) {
      return new JsonSchema().typesItem("object").description("An Atscript type, for its clients");
    }
    AtType<?> known = raw == null ? null : AtType.of(raw);
    AtNode node = known == null ? null : known.node();
    if (node == null || node.schemas() == null) {
      return chain.hasNext() ? chain.next().resolve(type, context, chain) : null;
    }
    Map<String, Object> schema = node.jsonSchemaReference();
    return of(schema, node.schemas(), node.schemas().reached(schema), context::defineModel);
  }

  /** The schema for a document, which gets the definitions it needs. */
  synchronized Schema<?> of(
      Map<String, Object> schema,
      JsonSchemas models,
      Map<String, Object> definitions,
      BiConsumer<String, Schema<?>> document) {
    definitions.forEach(
        (name, definition) -> document.accept(name(models, name), converted(definition, models)));
    return converted(schema, models);
  }

  private Schema<?> converted(Object schema, JsonSchemas models) {
    return Json31.mapper().convertValue(rewritten(schema, models), Schema.class);
  }

  private String name(JsonSchemas models, String name) {
    return names
        .computeIfAbsent(models, one -> new HashMap<>())
        .computeIfAbsent(
            name,
            asked -> {
              String free = asked;
              for (int i = 1; taken.containsKey(free); i++) {
                free = asked + "_" + i;
              }
              taken.put(free, models);
              return free;
            });
  }

  private Object rewritten(Object at, JsonSchemas models) {
    if (at instanceof List<?> list) {
      return list.stream().map(item -> rewritten(item, models)).toList();
    }
    if (at instanceof String text && text.startsWith(DEFINITIONS)) {
      return COMPONENTS + name(models, text.substring(DEFINITIONS.length()));
    }
    if (!(at instanceof Map<?, ?> object)) {
      return at;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    object.forEach(
        (key, value) -> {
          if (key.equals("items") && value instanceof List<?>) {
            // (a tuple, as JSON Schema writes it since 2020)
            out.put("prefixItems", rewritten(value, models));
          } else if (key.equals("mapping") && value instanceof Map<?, ?> branches) {
            // (a branch without a name cannot be pointed at from here)
            Map<Object, Object> named = new LinkedHashMap<>(branches);
            named.values().removeIf(target -> !String.valueOf(target).startsWith(DEFINITIONS));
            if (!named.isEmpty()) {
              out.put("mapping", rewritten(named, models));
            }
          } else if (!key.equals("additionalItems")) {
            out.put((String) key, rewritten(value, models));
          }
        });
    return out;
  }
}
