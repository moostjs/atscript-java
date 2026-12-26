package dev.atscript.db;

import dev.atscript.AtNode;
import dev.atscript.JsonSchemas;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * The JSON Schemas of what clients of a table get and send: its model with the parts that differ. A
 * row holds only the fields that were asked for; a new row needs no field the server fills in; a
 * patch may hold operators.
 *
 * <p>They are references to {@linkplain #definitions() definitions}: {@code #/$defs/Order.Row}.
 * Rules are about requests, and not regarded here: a schema names every field of the model.
 */
public final class TableSchemas {
  private static final String REF = "#/$defs/";

  /** Changes of a number: {@code {"$inc": 1}}. */
  private static final String CHANGE = "Atscript.Change";

  private static final Map<String, Object> CHANGES =
      Map.of(
          "type", "object",
          "description", "Changes the stored number: adds to it, takes from it or multiplies it.",
          "properties",
              new TreeMap<>(
                  Map.of(
                      "$inc", Map.of("type", "number"),
                      "$dec", Map.of("type", "number"),
                      "$mul", Map.of("type", "number"))),
          "additionalProperties", false,
          "minProperties", 1,
          "maxProperties", 1);

  private enum Kind {
    ROW("Row", "a row"),
    INPUT("Input", "a new row"),
    /** A new row beside another, or one there is: by its key, perhaps with changes. */
    RELATED("Related", "a related row"),
    PATCH("Patch", "changes of a row");

    final String suffix;
    final String title;

    Kind(String suffix, String title) {
      this.suffix = suffix;
      this.title = title;
    }
  }

  private final AtTable table;
  private final JsonSchemas models;
  private final Map<String, Object> own = new LinkedHashMap<>();

  private TableSchemas(AtTable table) {
    this.table = table;
    this.models = table.type().schemas();
  }

  /** Null for a table that was generated without JSON Schemas. */
  public static TableSchemas of(AtTable table) {
    return table.type().schemas() == null ? null : new TableSchemas(table);
  }

  /** The schemas this one is made of. */
  public JsonSchemas models() {
    return models;
  }

  /** A row as it is read. */
  public Map<String, Object> row() {
    return of(table, Kind.ROW);
  }

  /** A row to be inserted, or to take the place of another; null where rows cannot be written. */
  public Map<String, Object> input() {
    return written() == null ? null : of(written(), Kind.INPUT);
  }

  /** What to change of a row, with the fields that say which one it is. */
  public Map<String, Object> patch() {
    return written() == null ? null : of(written(), Kind.PATCH);
  }

  private AtTable written() {
    return table.view() ? table.entry() : table;
  }

  /** All that was referred to so far, by name. */
  public Map<String, Object> definitions() {
    Map<String, Object> out = new LinkedHashMap<>(models.reached(new ArrayList<>(own.values())));
    out.putAll(own);
    return out;
  }

  private Map<String, Object> of(AtTable of, Kind kind) {
    Map<String, Object> model = of.type().jsonSchemaReference();
    String base = ((String) reference(model)).substring(REF.length());
    String name = base + "." + kind.suffix;
    if (!own.containsKey(name)) {
      // (rows may hold rows of the same table)
      own.put(name, Map.of());
      own.put(name, made(of, Values.object(models.definitions().get(base)), kind));
    }
    return Map.of("$ref", REF + name);
  }

  /** (beside a reference there may be what the use of a type adds to it) */
  private static Object reference(Map<String, Object> schema) {
    return schema.containsKey("$ref")
        ? schema.get("$ref")
        : Values.object(((List<?>) schema.get("allOf")).get(0)).get("$ref");
  }

  private Map<String, Object> made(AtTable of, Map<String, Object> model, Kind kind) {
    Map<String, Object> out = Values.object(Values.copy(model));
    // (tools show the title in place of the name)
    out.computeIfPresent("title", (key, title) -> title + ": " + kind.title);
    Map<String, Object> fields = Values.object(out.get("properties"));
    Set<String> required = new HashSet<>();
    ((List<?>) out.getOrDefault("required", List.of())).forEach(name -> required.add((String) name));
    WriteLayout writes = of.writes();
    for (AtTable.Relation relation : of.relations()) {
      if (kind != Kind.ROW && writes.depth == 0) {
        fields.remove(relation.name());
      } else if (fields.containsKey(relation.name())) {
        fields.put(relation.name(), related(of, relation, kind));
      }
      required.remove(relation.name());
      if (kind == Kind.INPUT && RelatedEntries.to(relation)) {
        // (the row it refers to may come with it)
        required.removeAll(relation.local());
      }
    }
    for (String path : kind == Kind.ROW ? of.objects().keySet() : writes.merge) {
      if (kind == Kind.ROW || kind != Kind.INPUT && merged(writes, path)) {
        // (only some of its fields may be there)
        Map<String, Object> object = object(out, path);
        if (object != null) {
          object.remove("required");
        }
      }
    }
    if (kind != Kind.INPUT) {
      // (a tool would write them over what is stored, or show them for what was not asked for)
      of.columns().keySet().forEach(path -> withoutDefault(out, of, path));
      of.objects().keySet().forEach(path -> withoutDefault(out, of, path));
    }
    for (AtColumn column : of.columns().values()) {
      String path = column.path();
      boolean hidden =
          switch (kind) {
            case ROW -> column.writeOnly();
            case INPUT, RELATED ->
                column.derived() || column.computed() || writes.updateOnly.contains(path)
                    || writes.count.contains(path);
            case PATCH ->
                column.derived() || column.computed() || writes.insertOnly.contains(path)
                    || writes.count.contains(path);
          };
      int dot = path.lastIndexOf('.');
      String name = path.substring(dot + 1);
      if (hidden) {
        Map<String, Object> object = object(out, path.substring(0, Math.max(dot, 0)));
        if (object != null) {
          Values.object(object.get("properties")).remove(name);
          optional(object, name);
        }
        required.remove(path);
      } else if (kind == Kind.PATCH
          && !column.key()
          && (dot < 0 || merged(writes, path.substring(0, dot)))) {
        Map<String, Object> object = object(out, path.substring(0, Math.max(dot, 0)));
        if (object != null) {
          Values.object(object.get("properties"))
              .computeIfPresent(name, (key, schema) -> changed(column, Values.object(schema)));
        }
      }
      if ((kind == Kind.PATCH || kind == Kind.RELATED) && column.writeOnly() && dot > 0) {
        // (a client that read the object did not see it)
        filled(out, required, path);
      }
      if (kind == Kind.INPUT && (column.defaultKind() != null || madeByDatabase(of, column))) {
        filled(out, required, path);
      }
    }
    if (kind == Kind.INPUT) {
      writes.defaults.forEach(filled -> filled(out, required, filled.path()));
      writes.now.forEach(path -> filled(out, required, path));
      if (of.versionColumn() != null) {
        required.remove(of.versionColumn());
      }
      if (of.ownership() != null && of.ownership().fields() != null) {
        // (a request works on the rows of one owner, who is filled in)
        of.ownership().fields().forEach(field -> filled(out, required, field.path()));
      }
    }
    out.remove("required");
    if (kind == Kind.INPUT && !required.isEmpty()) {
      out.put("required", fields.keySet().stream().filter(required::contains).toList());
    }
    return out;
  }

  private void withoutDefault(Map<String, Object> model, AtTable of, String path) {
    AtNode field = of.type();
    for (String name : path.split("\\.")) {
      field = field == null ? null : field.prop(name);
    }
    if (field == null || field.meta("meta.default") == null) {
      return;
    }
    int dot = path.lastIndexOf('.');
    Map<String, Object> object = object(model, path.substring(0, Math.max(dot, 0)));
    if (object != null) {
      Values.object(object.get("properties"))
          .computeIfPresent(
              path.substring(dot + 1),
              (name, schema) -> {
                Map<String, Object> out = new LinkedHashMap<>(Values.object(schema));
                out.remove("default");
                return out;
              });
    }
  }

  /** (MongoDB) */
  private static boolean madeByDatabase(AtTable table, AtColumn column) {
    return table.dialect().documents() && column.path().equals("_id");
  }

  private Map<String, Object> related(AtTable of, AtTable.Relation relation, Kind kind) {
    AtTable target = of.related(relation);
    Map<String, Object> row = of(target, kind == Kind.INPUT ? Kind.RELATED : kind);
    if (!relation.many()) {
      return row;
    }
    return kind == Kind.PATCH
        ? lists(of(target, Kind.RELATED), row)
        : Map.of("type", "array", "items", row);
  }

  /** The operators on a list, with what each takes. */
  private static Map<String, Object> lists(Object whole, Object part) {
    Map<String, Object> operators = new LinkedHashMap<>();
    for (String operator : List.of("$replace", "$insert", "$upsert")) {
      operators.put(operator, Map.of("type", "array", "items", whole));
    }
    for (String operator : List.of("$update", "$remove")) {
      operators.put(operator, Map.of("type", "array", "items", part));
    }
    return Map.of(
        "type", "object",
        "description", "Changes the stored list: adds, changes or removes items.",
        "properties", operators,
        "additionalProperties", false);
  }

  /** The value of a field, or operators that make it out of the stored one. */
  private Map<String, Object> changed(AtColumn column, Map<String, Object> schema) {
    Map<String, Object> operators;
    if (Set.of("number", "long", "decimal").contains(column.design()) && !column.encrypted()) {
      own.putIfAbsent(CHANGE, CHANGES);
      operators = Map.of("$ref", REF + CHANGE);
    } else if (schema.get("items") instanceof Map<?, ?> item && !column.encrypted()) {
      operators = lists(item, Map.of());
    } else {
      return schema;
    }
    return Map.of("anyOf", List.of(schema, operators));
  }

  /** The server gives it a value where a client gives none. */
  private void filled(Map<String, Object> model, Set<String> required, String path) {
    int dot = path.lastIndexOf('.');
    if (dot < 0) {
      required.remove(path);
    } else {
      Map<String, Object> object = object(model, path.substring(0, dot));
      if (object != null) {
        optional(object, path.substring(dot + 1));
      }
    }
  }

  private static void optional(Map<String, Object> object, String field) {
    if (object.get("required") instanceof List<?> names) {
      object.put("required", names.stream().filter(name -> !name.equals(field)).toList());
    }
  }

  /** Whether a patch may name some fields of an object, and leaves the others as they are. */
  private static boolean merged(WriteLayout writes, String path) {
    for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
      if (!writes.merge.contains(path.substring(0, dot))) {
        return false;
      }
    }
    return writes.merge.contains(path);
  }

  /**
   * The schema of the object at a path, to be changed for this table alone: where it is one of the
   * definitions, a copy takes its place. Null where it is no single object.
   */
  private Map<String, Object> object(Map<String, Object> model, String path) {
    Map<String, Object> at = model;
    if (path.isEmpty()) {
      return at;
    }
    for (String name : path.split("\\.")) {
      Map<String, Object> fields = Values.object(at.get("properties"));
      if (!(fields.get(name) instanceof Map<?, ?> schema)) {
        return null;
      }
      Map<String, Object> own = own(Values.object(schema));
      fields.put(name, own);
      if (own.get("anyOf") instanceof List<?> branches) {
        own = Values.object(branches.get(0));
      }
      if (!(own.get("properties") instanceof Map)) {
        return null;
      }
      at = own;
    }
    return at;
  }

  private Map<String, Object> own(Map<String, Object> schema) {
    if (schema.get("$ref") instanceof String ref) {
      Map<String, Object> out =
          Values.object(Values.copy(models.definitions().get(ref.substring(REF.length()))));
      schema.forEach(out::put);
      out.remove("$ref");
      return out;
    }
    // (beside the reference: what this use of the type adds to it)
    if (schema.get("allOf") instanceof List<?> all
        && all.size() == 1
        && Values.object(all.get(0)).get("$ref") instanceof String) {
      Map<String, Object> out = own(Values.object(all.get(0)));
      schema.forEach(out::put);
      out.remove("allOf");
      return out;
    }
    if (schema.get("anyOf") instanceof List<?> branches
        && branches.size() == 2
        && Map.of("type", "null").equals(branches.get(1))) {
      Map<String, Object> out = new LinkedHashMap<>(schema);
      out.put("anyOf", List.of(own(Values.object(branches.get(0))), branches.get(1)));
      return out;
    }
    return schema;
  }
}
