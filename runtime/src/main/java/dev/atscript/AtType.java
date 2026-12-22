package dev.atscript;

import java.lang.reflect.Modifier;
import java.util.function.Function;

/** An Atscript type together with its generated Java class ({@code Order.TYPE}). */
public final class AtType<T> {
  private static final ClassValue<AtType<?>[]> TYPES =
      new ClassValue<>() {
        @Override
        protected AtType<?>[] computeValue(Class<?> type) {
          try {
            var field = type.getField("TYPE");
            if (field.getDeclaringClass() == type
                && field.getType() == AtType.class
                && Modifier.isStatic(field.getModifiers())) {
              return new AtType<?>[] {(AtType<?>) field.get(null)};
            }
          } catch (NoSuchFieldException | IllegalAccessException e) {
            // (no generated class)
          }
          return new AtType<?>[] {null};
        }
      };

  private final Class<T> javaType;
  private final AtNode node;
  private final Function<Object, T> bind;
  private final Validator validator;

  public AtType(Class<T> javaType, AtNode node, Function<Object, T> bind) {
    this.javaType = javaType;
    this.node = node;
    this.bind = bind;
    this.validator = node.validator();
  }

  /** The type of a generated class, or null for any other class. */
  @SuppressWarnings("unchecked")
  public static <T> AtType<T> of(Class<T> javaType) {
    return (AtType<T>) TYPES.get(javaType)[0];
  }

  public Class<T> javaType() {
    return javaType;
  }

  /** The structure and metadata of the type. */
  public AtNode node() {
    return node;
  }

  /** A validator with the default options. */
  public Validator validator() {
    return validator;
  }

  /**
   * Validates a plain JSON value and turns it into the class.
   *
   * @throws ValidationException when it does not match the type
   */
  public T parse(Object json) {
    return bind.apply(validator.require(json));
  }

  /** {@link #parse(Object)} with other options than the default ones. */
  public T parse(Object json, ValidatorOptions options) {
    return bind.apply(node.validator(options).require(json));
  }

  /** Reads a JSON text, validates it and turns it into the class. */
  public T parseJson(String json) {
    return parse(AtJson.parse(json));
  }

  /** Turns a plain JSON value that is known to be valid into the class. */
  public T bind(Object json) {
    return bind.apply(json);
  }
}
