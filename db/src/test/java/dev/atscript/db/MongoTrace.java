package dev.atscript.db;

import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.Sorts;
import dev.atscript.AtJson;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.json.JsonMode;
import org.bson.json.JsonWriterSettings;

/** What a request does to a database of MongoDB, and undoing it: as {@code mongo-trace.ts} does. */
final class MongoTrace {
  private record At(String collection, Object id) {}

  private static final JsonWriterSettings EXACT =
      JsonWriterSettings.builder().outputMode(JsonMode.EXTENDED).build();

  private final com.mongodb.client.MongoDatabase database;
  private final MongoCollection<Document> log;
  private final Map<At, Document> stored = new LinkedHashMap<>();
  private Object from;

  MongoTrace(ConnectionString address) {
    MongoClient client = MongoClients.create(address);
    database = client.getDatabase(address.getDatabase());
    log = client.getDatabase("local").getCollection("oplog.rs");
    for (Document one : database.listCollections()) {
      if ("collection".equals(one.getString("type"))) {
        String name = one.getString("name");
        database
            .getCollection(name)
            .find()
            .forEach(row -> stored.put(new At(name, row.get("_id")), row));
      }
    }
    from = now();
  }

  private Object now() {
    return log.find().sort(Sorts.descending("$natural")).first().get("ts");
  }

  private void add(Document entry, Map<At, Boolean> out) {
    if (!(entry.get("o") instanceof Document change)) {
      return;
    }
    if (change.get("applyOps") instanceof List<?> several) {
      several.forEach(one -> add((Document) one, out));
    }
    String space = entry.getString("ns");
    if (!"iud".contains(entry.getString("op")) || !space.startsWith(database.getName() + ".")) {
      return;
    }
    Document of = entry.getString("op").equals("u") ? (Document) entry.get("o2") : change;
    out.put(new At(space.substring(database.getName().length() + 1), of.get("_id")), true);
  }

  private static String line(At at, Document row) {
    return at.collection + " " + Values.canonical(AtJson.parse(row.toJson(EXACT)));
  }

  /** The documents gone and the new ones since the last time; the old ones are put back. */
  List<List<String>> takeBack() {
    Map<At, Boolean> writes = new LinkedHashMap<>();
    log.find(Filters.gt("ts", from)).forEach(entry -> add(entry, writes));
    List<String> gone = new ArrayList<>();
    List<String> made = new ArrayList<>();
    for (At at : writes.keySet()) {
      Document before = stored.get(at);
      Document after = database.getCollection(at.collection).find(Filters.eq(at.id)).first();
      String old = before == null ? null : line(at, before);
      String fresh = after == null ? null : line(at, after);
      if (java.util.Objects.equals(old, fresh)) {
        continue;
      }
      if (old != null) {
        gone.add(old);
      }
      if (fresh != null) {
        made.add(fresh);
      }
    }
    // (all go before any comes back: their keys may be in the way)
    writes.keySet().forEach(at -> database.getCollection(at.collection).deleteOne(Filters.eq(at.id)));
    for (At at : writes.keySet()) {
      if (stored.containsKey(at)) {
        database
            .getCollection(at.collection)
            .replaceOne(Filters.eq(at.id), stored.get(at), new ReplaceOptions().upsert(true));
      }
    }
    if (!writes.isEmpty()) {
      from = now();
    }
    return List.of(gone.stream().sorted().toList(), made.stream().sorted().toList());
  }
}
