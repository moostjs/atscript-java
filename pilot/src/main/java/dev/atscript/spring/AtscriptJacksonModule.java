package dev.atscript.spring;

import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtSerializer;
import dev.atscript.AtType;
import dev.atscript.SerializeOptions;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.std.StdDeserializer;
import tools.jackson.databind.module.SimpleDeserializers;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/**
 * Teaches Jackson the generated classes: reading one validates it, wherever it stands in a value
 * (a request body, a list, a field of another class). An {@link AtNode} is written as the type
 * clients build forms and tables from.
 */
public final class AtscriptJacksonModule extends SimpleModule {
  public AtscriptJacksonModule() {
    super("atscript");
    addSerializer(AtModel.class, new ModelSerializer());
    addSerializer(AtNode.class, new TypeSerializer());
    setDeserializers(new ModelDeserializers());
  }

  private static final class ModelSerializer extends StdSerializer<AtModel> {
    ModelSerializer() {
      super(AtModel.class);
    }

    @Override
    public void serialize(AtModel value, JsonGenerator out, SerializationContext context) {
      context.writeValue(out, value.toMap());
    }
  }

  private static final class TypeSerializer extends StdSerializer<AtNode> {
    /** Types never change, and there are as many as the models have. */
    private final transient Map<AtNode, String> written = new ConcurrentHashMap<>();

    TypeSerializer() {
      super(AtNode.class);
    }

    @Override
    public void serialize(AtNode value, JsonGenerator out, SerializationContext context) {
      out.writeRawValue(
          written.computeIfAbsent(
              value, type -> AtSerializer.toJson(type, SerializeOptions.DEFAULT.refDepth(0.5))));
    }
  }

  private static final class ModelDeserializers extends SimpleDeserializers {
    @Override
    public ValueDeserializer<?> findBeanDeserializer(
        JavaType type, DeserializationConfig config, BeanDescription.Supplier description) {
      AtType<?> model = AtType.of(type.getRawClass());
      return model == null
          ? super.findBeanDeserializer(type, config, description)
          : new ModelDeserializer(model);
    }

    @Override
    public ValueDeserializer<?> findEnumDeserializer(
        JavaType type, DeserializationConfig config, BeanDescription.Supplier description) {
      AtType<?> model = AtType.of(type.getRawClass());
      return model == null
          ? super.findEnumDeserializer(type, config, description)
          : new ModelDeserializer(model);
    }
  }

  private static final class ModelDeserializer extends StdDeserializer<Object> {
    private final transient AtType<?> type;

    ModelDeserializer(AtType<?> type) {
      super(type.javaType());
      this.type = type;
    }

    @Override
    public Object deserialize(JsonParser in, DeserializationContext context) {
      return type.parse(context.readValue(in, Object.class));
    }
  }
}
