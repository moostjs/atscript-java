package dev.atscript.astest;

import static dev.atscript.astest.Fixtures.json;
import static dev.atscript.astest.Fixtures.parse;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Writes of many rows, which clients cannot ask for: an application gives them a path of its own. */
@RestController
class Many {
  private static final class TakenBack extends RuntimeException {
    private static final long serialVersionUID = 1;
  }

  private final Database database;

  Many(Database database) {
    this.database = database;
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return raw == null ? Map.of() : (Map<String, Object>) raw;
  }

  private static Take take(Map<String, Object> options) {
    Take out =
        options.get("limit") == null
            ? Take.ALL
            : Take.first(((Number) options.get("limit")).longValue());
    for (var entry : object(options.get("sort")).entrySet()) {
      out =
          ((Number) entry.getValue()).intValue() < 0
              ? out.byDescending(entry.getKey())
              : out.by(entry.getKey());
    }
    return out;
  }

  private static Map<String, Object> counts(Rows.Changed changed) {
    return Map.of("matchedCount", changed.matched(), "modifiedCount", changed.modified());
  }

  private <T extends AtModel> Map<String, Object> update(
      AtType<T> type, Map<String, Object> body) {
    Rows<T> rows = Rows.of(type, database);
    Map<String, Object> filter = object(body.get("filter"));
    Supplier<Map<String, Object>> run =
        () ->
            counts(rows.updateMany(filter, object(body.get("data")), take(object(body.get("opts")))));
    if ("read-first".equals(body.get("tx"))) {
      return database.transaction(
          () -> {
            rows.find(filter);
            try {
              Thread.sleep(((Number) body.get("delayMs")).longValue());
            } catch (InterruptedException e) {
              throw new IllegalStateException(e);
            }
            return run.get();
          });
    }
    if (!"rollback".equals(body.get("tx"))) {
      return run.get();
    }
    AtomicReference<Map<String, Object>> out = new AtomicReference<>();
    try {
      database.transaction(
          () -> {
            out.set(run.get());
            throw new TakenBack();
          });
    } catch (TakenBack e) {
      // (as asked)
    }
    return out.get();
  }

  @PostMapping("/db/products/update-many")
  ResponseEntity<byte[]> products(@RequestBody byte[] raw) {
    return json(update(Product.TYPE, object(parse(raw))));
  }

  @PostMapping("/db/vx-records/update-many")
  ResponseEntity<byte[]> records(@RequestBody byte[] raw) {
    return json(update(VxRecord.TYPE, object(parse(raw))));
  }

  @PostMapping("/db/mp-places/update-many")
  ResponseEntity<byte[]> places(@RequestBody byte[] raw) {
    return json(update(MpPlace.TYPE, object(parse(raw))));
  }

  @PostMapping("/db/op-limits/update-many")
  ResponseEntity<byte[]> limited(@RequestBody byte[] raw) {
    return json(update(OpLimit.TYPE, object(parse(raw))));
  }

  /** (with what no client reads) */
  @PostMapping("/db/op-limits/stored")
  ResponseEntity<byte[]> stored(@RequestBody byte[] raw) {
    Map<String, Object> id = Map.of("id", object(parse(raw)).get("id"));
    return json(Rows.of(OpLimit.TYPE, database).first(id).orElseThrow().toMap());
  }

  @PostMapping("/db/rf-probes/update-many")
  ResponseEntity<byte[]> related(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    return attempt(() -> update(typeOf(body), body));
  }

  @PostMapping("/db/rf-probes/delete-one")
  ResponseEntity<byte[]> remove(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    AtType<? extends AtModel> type = typeOf(body);
    String key = Fixtures.table(type).primaryKey().get(0);
    return attempt(
        () ->
            Map.of(
                "deletedCount",
                Rows.of(type, database)
                    .removeMany(
                        Map.of(
                            "$and",
                            List.of(Map.of(key, body.get("id")), object(body.get("scope")))),
                        Take.first(1))));
  }

  @SuppressWarnings("unchecked")
  private static AtType<? extends AtModel> typeOf(Map<String, Object> body) {
    return (AtType<? extends AtModel>) Probes.named(body.get("table"));
  }

  private static ResponseEntity<byte[]> attempt(Supplier<Object> work) {
    try {
      return json(Map.of("result", work.get()));
    } catch (RequestException e) {
      return json(Map.of("error", e.body()));
    }
  }

  @PostMapping("/db/touch-tasks/touch-many")
  @SuppressWarnings("unchecked")
  ResponseEntity<byte[]> touch(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    List<Map<String, Object>> keys = (List<Map<String, Object>>) body.get("keys");
    Rows<VersionedTask> tasks = Rows.of(VersionedTask.TYPE, database);
    return json(
        counts("any".equals(body.get("require")) ? tasks.touchAny(keys) : tasks.touch(keys)));
  }
}
