package dev.atscript;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Conversions of validated JSON values, for generated classes. Not meant to be called by hand. */
public final class Bind {
  private Bind() {}

  @SuppressWarnings("unchecked")
  public static Map<String, Object> object(Object json) {
    return (Map<String, Object>) json;
  }

  public static String string(Object json) {
    return (String) json;
  }

  public static Boolean bool(Object json) {
    return (Boolean) json;
  }

  public static Double number(Object json) {
    return json == null ? null : (Double) ((Number) json).doubleValue();
  }

  /** A whole number; one a Java {@code long} cannot hold is an error, never rounded. */
  public static Long integer(Object json) {
    if (json == null) {
      return null;
    }
    double d = ((Number) json).doubleValue();
    if (json instanceof Long || json instanceof Integer) {
      return ((Number) json).longValue();
    }
    if (d < -0x1p63 || d >= 0x1p63) {
      throw new ValidationException(
          List.of(ValidationError.of("", "Number " + Js.number(d) + " is too large")));
    }
    return (long) d;
  }

  public static Integer int32(Object json) {
    // (sized integers are checked against their range)
    Long value = integer(json);
    return value == null ? null : (Integer) value.intValue();
  }

  public static BigDecimal decimal(Object json) {
    return json == null ? null : new BigDecimal((String) json);
  }

  public static Long int64(Object json) {
    return json == null ? null : Long.valueOf((String) json);
  }

  public static <T> List<T> list(Object json, Function<Object, T> item) {
    if (json == null) {
      return null;
    }
    List<?> in = (List<?>) json;
    List<T> out = new ArrayList<>(in.size());
    for (Object value : in) {
      out.add(value == null ? null : item.apply(value));
    }
    return out;
  }

  public static <T> Map<String, T> map(Object json, Function<Object, T> item) {
    return json == null ? null : rest(object(json), item);
  }

  /** The properties of an object besides the declared ones. */
  public static <T> Map<String, T> rest(
      Map<String, Object> json, Function<Object, T> item, String... declared) {
    Map<String, T> out = new LinkedHashMap<>();
    List<String> known = List.of(declared);
    json.forEach(
        (key, value) -> {
          if (!known.contains(key)) {
            out.put(key, value == null ? null : item.apply(value));
          }
        });
    return out;
  }

  /** {@code null} stays; anything else goes through {@code convert}. */
  public static <T> T value(Object json, Function<Object, T> convert) {
    return json == null ? null : convert.apply(json);
  }

  /** The first type of a union that the value matches. */
  @SafeVarargs
  public static <T> T union(Object json, AtType<? extends T>... branches) {
    if (json == null) {
      return null;
    }
    for (AtType<? extends T> branch : branches) {
      if (new FastCheck(ValidatorOptions.DEFAULT).check(branch.node(), json)) {
        return branch.bind(json);
      }
    }
    // (validated with unknown properties let through)
    for (AtType<? extends T> branch : branches) {
      if (branch.node().validator(IGNORE_UNKNOWN).isValid(json)) {
        return branch.bind(json);
      }
    }
    throw new IllegalArgumentException("The value matches no type of the union");
  }

  private static final ValidatorOptions IGNORE_UNKNOWN =
      ValidatorOptions.DEFAULT.unknownProps(ValidatorOptions.UnknownProps.IGNORE);

  /** Back to JSON: decimals and 64-bit integers are text. */
  public static String text(BigDecimal value) {
    return value == null ? null : value.toPlainString();
  }

  public static String text(Long value) {
    return value == null ? null : value.toString();
  }

  public static Object json(AtModel value) {
    return value == null ? null : value.toMap();
  }

  public static <T> List<Object> listJson(List<T> value, Function<T, Object> item) {
    if (value == null) {
      return null;
    }
    List<Object> out = new ArrayList<>(value.size());
    for (T entry : value) {
      out.add(entry == null ? null : item.apply(entry));
    }
    return out;
  }

  public static <T> Map<String, Object> mapJson(Map<String, T> value, Function<T, Object> item) {
    if (value == null) {
      return null;
    }
    Map<String, Object> out = new LinkedHashMap<>();
    value.forEach((key, entry) -> out.put(key, entry == null ? null : item.apply(entry)));
    return out;
  }
}
