package dev.atscript.arbac.spring;

import dev.atscript.AtGraph;
import dev.atscript.AtJson;
import dev.atscript.AtModel;
import dev.atscript.AtNode;
import dev.atscript.AtType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.jdbc.DataSourceBuilder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** The models and the database of conformance/sqlite.ts, for controllers without generated classes. */
final class Served {
  static final Path DIR = Path.of("../conformance/golden/sqlite");
  static final AtGraph GRAPH = AtGraph.parse(read("graph.json"));

  /** Models of lists that are in no table. */
  private static final AtGraph LISTS =
      AtGraph.parse(AtJson.write(object(AtJson.parse(read("../lists.json"))).get("graph")));

  private Served() {}

  static String read(String name) {
    try {
      return Files.readString(DIR.resolve(name));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** A row of any model. */
  record Any(Map<String, Object> toMap) implements AtModel {}

  /** {@code name}: as {@code orders.as#Task}. */
  static AtType<Any> type(String name) {
    String[] at = name.split("#");
    AtNode node = (at[0].equals("values.as") ? LISTS : GRAPH).type(at[0], at[1]);
    return new AtType<>(Any.class, node, row -> new Any(object(row)));
  }

  /** What the recording computes: the values of what a field is computed from. */
  static void compute(String type, List<Map<String, Object>> rows, Set<String> fields) {
    Map<String, Object> from = object(type(type).node().layout().get("host"));
    for (Map<String, Object> row : rows) {
      for (String field : fields) {
        List<Object> values = new ArrayList<>();
        for (Object input : (List<?>) from.get(field)) {
          Object value = row;
          for (String step : ((String) input).split("\\.")) {
            value = value instanceof Map<?, ?> map ? map.get(step) : null;
          }
          values.add(value);
        }
        row.put(field, values);
      }
    }
  }

  /** A copy of the database, for as long as the tests run. */
  static javax.sql.DataSource copy() {
    try {
      Path file = Files.createTempFile("tables", ".db");
      file.toFile().deleteOnExit();
      Files.copy(DIR.resolve("tables.db"), file, StandardCopyOption.REPLACE_EXISTING);
      return DataSourceBuilder.create().url("jdbc:sqlite:" + file + "?foreign_keys=true&transaction_mode=IMMEDIATE").build();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Serves a controller at the name of its bean, so that there can be many of one class. */
  static final class ByName extends RequestMappingHandlerMapping {
    @Override
    protected void registerHandlerMethod(
        Object handler, Method method, RequestMappingInfo mapping) {
      boolean named = handler instanceof String name && name.startsWith("/");
      super.registerHandlerMethod(
          handler,
          method,
          named
              ? RequestMappingInfo.paths((String) handler)
                  .options(getBuilderConfiguration())
                  .build()
                  .combine(mapping)
              : mapping);
    }

    @Override
    protected HandlerMethod createHandlerMethod(Object handler, Method method) {
      return super.createHandlerMethod(handler, method);
    }
  }

  static String canonical(String json) {
    try {
      return AtJson.write(sorted(AtJson.parse(json)));
    } catch (IllegalArgumentException e) {
      return json;
    }
  }

  private static Object sorted(Object value) {
    if (value instanceof List<?> list) {
      return list.stream().map(Served::sorted).toList();
    }
    if (value instanceof Map<?, ?> map) {
      Map<String, Object> out = new java.util.TreeMap<>();
      map.forEach((key, one) -> out.put((String) key, sorted(one)));
      return out;
    }
    return value;
  }

  @SuppressWarnings("unchecked")
  static Map<String, Object> object(Object raw) {
    return (Map<String, Object>) raw;
  }
}
