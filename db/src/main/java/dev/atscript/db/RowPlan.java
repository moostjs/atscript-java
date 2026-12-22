package dev.atscript.db;

import dev.atscript.AtJson;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

/** Builds the rows clients get from the cells of the selected columns. */
final class RowPlan {
  /** A field of a row: one column, or an object made of several. */
  private static final class Field {
    final String name;
    AtColumn column;
    int cell;
    AtTable.Empty empty;
    final Map<String, Field> fields = new LinkedHashMap<>();

    Field(String name) {
      this.name = name;
    }
  }

  private final Field[] top;
  private final Map<Field, Field[]> children = new java.util.IdentityHashMap<>();
  private final boolean view;

  /** Rows of the first {@code shown} columns; the cells of the others are left out. */
  RowPlan(AtTable table, List<AtColumn> columns, int shown) {
    this(table, columns, IntStream.range(0, shown).toArray());
  }

  /** Rows of the columns at some places among the cells. */
  RowPlan(AtTable table, List<AtColumn> columns, int[] shown) {
    view = table.view();
    Field root = new Field("");
    for (int i : shown) {
      AtColumn column = columns.get(i);
      Field at = root;
      String path = column.path();
      if (column.storage() != AtColumn.Storage.COLUMN) {
        for (int dot = path.indexOf('.'); dot > 0; dot = path.indexOf('.', dot + 1)) {
          String around = path.substring(0, dot);
          at = at.fields.computeIfAbsent(around.substring(around.lastIndexOf('.') + 1), Field::new);
          at.empty = table.objects().getOrDefault(around, AtTable.Empty.REQUIRED);
        }
        path = path.substring(path.lastIndexOf('.') + 1);
      }
      Field field = at.fields.computeIfAbsent(path, Field::new);
      field.column = column;
      field.cell = i;
    }
    top = flatten(root);
  }

  private Field[] flatten(Field field) {
    for (Field child : field.fields.values()) {
      if (child.column == null) {
        children.put(child, flatten(child));
      }
    }
    return field.fields.values().toArray(Field[]::new);
  }

  Map<String, Object> row(Object[] cells) {
    Map<String, Object> out = new LinkedHashMap<>(capacity(top.length));
    for (Field field : top) {
      if (field.column != null) {
        out.put(field.name, value(field.column, cells[field.cell], view));
      } else {
        object(out, field, cells);
      }
    }
    return out;
  }

  /** An object without a single value is what the model says an empty one stands for. */
  private void object(Map<String, Object> out, Field object, Object[] cells) {
    Field[] fields = children.get(object);
    Map<String, Object> made = new LinkedHashMap<>(capacity(fields.length));
    boolean empty = true;
    for (Field field : fields) {
      if (field.column == null) {
        object(made, field, cells);
        empty &= made.get(field.name) == null;
        continue;
      }
      Object value = value(field.column, cells[field.cell], view);
      if (value != null || !field.column.partial()) {
        made.put(field.name, value);
        empty &= value == null;
      }
    }
    if (!empty) {
      out.put(object.name, made);
    } else if (object.empty != AtTable.Empty.PARTIAL) {
      out.put(object.name, object.empty == AtTable.Empty.NULLABLE ? null : Map.of());
    }
  }

  private static int capacity(int size) {
    return size * 4 / 3 + 1;
  }

  /** A value of the database as the model has it: exact numbers as text, small ones as numbers. */
  static Object value(AtColumn column, Object cell, boolean view) {
    // (a sealed value comes as it was given)
    if (cell == null || column.encrypted()) {
      return cell;
    }
    if (column.point() && cell instanceof String hex) {
      return GeoPoint.parse(hex);
    }
    if (column.storage() == AtColumn.Storage.JSON) {
      // (text: a column that is not of a JSON type; the vector type writes a list as JSON does)
      return cell instanceof String text && (!column.json() || column.vector())
          ? AtJson.parse(text)
          : cell;
    }
    return switch (column.design()) {
      case "decimal" -> cell instanceof Number n ? Numbers.decimalText(n) : cell;
      case "long" ->
          // (a sum may be larger than any of them)
          cell instanceof BigDecimal sum
              ? sum.toPlainString()
              : cell instanceof Number n ? Long.toString(n.longValue()) : cell;
      case "number" ->
          // (an exact type is read as text; so is a sum or average in a view)
          column.numeric() || view ? Numbers.toNumber(cell) : cell;
      case "boolean" -> cell instanceof Number n ? (Object) (n.doubleValue() != 0) : cell;
      default -> cell;
    };
  }

  static List<Map<String, Object>> rows(RowPlan plan, List<Object[]> cells) {
    List<Map<String, Object>> out = new ArrayList<>(cells.size());
    for (Object[] row : cells) {
      out.add(plan.row(row));
    }
    return out;
  }
}
