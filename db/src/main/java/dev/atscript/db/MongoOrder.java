package dev.atscript.db;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.bson.Document;

/** Puts documents in an order. */
final class MongoOrder {
  private static final String FLAG = "__atscript_nulls_";

  /** A field to order by. {@code nullsFirst}: null for where the database has them. */
  record By(String name, boolean descending, Boolean nullsFirst) {
    /** Whether those without a value are to be where the database does not put them: it has them first. */
    private boolean placed() {
      return nullsFirst != null && nullsFirst == descending;
    }
  }

  private MongoOrder() {}

  /** The fields to order by. A flag stands before one that {@link By#placed} is said of. */
  static Document sort(List<By> keys) {
    Document out = new Document();
    for (int i = 0; i < keys.size(); i++) {
      By key = keys.get(i);
      if (key.placed()) {
        out.put(FLAG + i, key.nullsFirst ? -1 : 1);
      }
      out.putIfAbsent(key.name, key.descending ? -1 : 1);
    }
    return out;
  }

  /** The stage that makes the flags, or null when there are none. */
  static Document flags(List<By> keys) {
    Document out = new Document();
    for (int i = 0; i < keys.size(); i++) {
      if (keys.get(i).placed()) {
        out.put(FLAG + i, MongoExpr.isNull("$" + keys.get(i).name));
      }
    }
    return out.isEmpty() ? null : new Document("$addFields", out);
  }

  static List<Document> stages(List<By> keys) {
    List<Document> out = new ArrayList<>();
    if (!keys.isEmpty()) {
      out.addAll(Arrays.asList(flags(keys), new Document("$sort", sort(keys))));
      out.removeIf(java.util.Objects::isNull);
    }
    return out;
  }
}
