package dev.atscript.workflow.spring;

import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import dev.atscript.workflow.ContextMapper;
import java.math.BigDecimal;
import java.math.BigInteger;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;
import tools.jackson.databind.ser.std.StdSerializer;

/** Keeps the fields of contexts: what is null is left out, so that it can be told from what is known. */
final class JacksonContexts implements ContextMapper {
  /** The largest whole number JavaScript has exactly. */
  private static final long SAFE = (1L << 53) - 1;

  private final JsonMapper mapper;

  JacksonContexts(JsonMapper app) {
    SimpleModule exact = new SimpleModule("atscript-workflow");
    exact.addSerializer(BigDecimal.class, new Exact<>(BigDecimal.class));
    exact.addSerializer(BigInteger.class, new Exact<>(BigInteger.class));
    exact.addSerializer(Long.class, new Exact<>(Long.class));
    exact.addSerializer(long.class, new Exact<>(long.class));
    mapper =
        app.rebuild()
            .addModule(exact)
            .changeDefaultPropertyInclusion(all -> all.withValueInclusion(JsonInclude.Include.NON_NULL))
            .changeDefaultVisibility(
                all ->
                    all.withFieldVisibility(Visibility.ANY)
                        .withGetterVisibility(Visibility.NONE)
                        .withIsGetterVisibility(Visibility.NONE)
                        .withSetterVisibility(Visibility.NONE))
            .disable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
  }

  /** The numbers of JSON are those of JavaScript here: others are kept as texts, and read from them. */
  private static final class Exact<T extends Number> extends StdSerializer<T> {
    Exact(Class<T> type) {
      super(type);
    }

    @Override
    public void serialize(T value, JsonGenerator out, SerializationContext context) {
      if (value instanceof Long number && number >= -SAFE && number <= SAFE) {
        out.writeNumber(number);
      } else {
        out.writeString(value instanceof BigDecimal decimal ? decimal.toPlainString() : value.toString());
      }
    }
  }

  @Override
  public Object write(Object value) {
    return mapper.convertValue(value, Object.class);
  }

  @Override
  public <T> T read(Object value, Class<T> type) {
    return mapper.convertValue(value, type);
  }
}
