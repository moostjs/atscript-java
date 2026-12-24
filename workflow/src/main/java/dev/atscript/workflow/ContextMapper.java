package dev.atscript.workflow;

import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtType;
import java.util.Map;

/** Turns the contexts of workflows into plain JSON values and back. */
public interface ContextMapper {
  /** Knows generated models and maps. */
  ContextMapper PLAIN =
      new ContextMapper() {
        @Override
        public Object write(Object value) {
          return value instanceof AtModel model ? model.toMap() : value;
        }

        @Override
        public <T> T read(Object value, Class<T> type) {
          AtType<T> model = AtType.of(type);
          if (model != null) {
            return model.bind(value);
          }
          if (!type.isAssignableFrom(Map.class)) {
            throw new IllegalArgumentException("A context of " + type + " needs a ContextMapper");
          }
          // (a copy: the state is not to change with the context)
          return type.cast(AtJson.parse(AtJson.write(value)));
        }
      };

  /** Maps, lists, texts, numbers, booleans and null. */
  Object write(Object value);

  /** What a client is told: the same kinds of values, but only what the app shows of an object. */
  default Object tell(Object value) {
    return write(value);
  }

  /** A new object from what {@link #write} gave; an empty map for a workflow that starts. */
  <T> T read(Object value, Class<T> type);
}
