package dev.atscript.astest;

import static dev.atscript.astest.Fixtures.json;
import static dev.atscript.astest.Fixtures.parse;
import static dev.atscript.astest.Fixtures.table;

import dev.atscript.AtModel;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.db.Take;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A row that another transaction moves away while a write waits for it. */
@RestController
@RequestMapping("/db/mv-probes")
class Moves {
  private static final Map<String, Object> TAKEN = Map.of("note", "taken");

  /** (of one row by its key and a condition, or by another field) */
  private static final Take ONE = Take.first(1);

  private final Database database;
  private final Map<String, Supplier<Map<String, Object>>> ofSeats = new LinkedHashMap<>();
  private final Map<String, Supplier<Map<String, Object>>> ofRooms = new LinkedHashMap<>();

  Moves(Database database) {
    this.database = database;
    Rows<MvSeat> seats = Rows.of(MvSeat.TYPE, database);
    Map<String, Object> open = Map.of("id", 1, "state", "open");
    ofSeats.put("updateOne by key and condition", () -> matched(seats.updateMany(open, TAKEN, ONE)));
    ofSeats.put("deleteOne by key and condition", () -> deleted(seats.removeMany(open, ONE)));
    ofSeats.put(
        "updateOne with $cas",
        () ->
            matched(
                seats.update(Map.of("id", 1, "note", "taken", "$cas", Map.of("version", 0)))));
    ofSeats.put(
        "deleteOne with scope",
        () ->
            deleted(
                seats.removeMany(
                    Map.of("$and", List.of(Map.of("id", 1), Map.of("state", "open"))), ONE)));
    Rows<MvRoom> rooms = Rows.of(MvRoom.TYPE, database.of(Map.of("tenantId", "a")));
    Map<String, Object> code = Map.of("code", "r1");
    ofRooms.put(
        "of(): updateOne by key", () -> matched(rooms.update(Map.of("id", 1, "note", "taken"))));
    ofRooms.put("of(): deleteOne by key", () -> deleted(rooms.removeMany(Map.of("id", 1))));
    ofRooms.put(
        "of(): updateOne by another field", () -> matched(rooms.updateMany(code, TAKEN, ONE)));
    ofRooms.put("of(): deleteOne by another field", () -> deleted(rooms.removeMany(code, ONE)));
    ofRooms.put("of(): updateMany", () -> matched(rooms.updateMany(code, TAKEN)));
    ofRooms.put("of(): deleteMany", () -> deleted(rooms.removeMany(code)));
  }

  private static Map<String, Object> matched(Rows.Changed changed) {
    return Map.of("matchedCount", changed.matched());
  }

  private static Map<String, Object> deleted(long count) {
    return Map.of("deletedCount", count);
  }

  @GetMapping("/writes")
  List<String> writes() {
    return Stream.concat(ofSeats.keySet().stream(), ofRooms.keySet().stream())
        .toList();
  }

  /** (the library leaves the level to the connection) */
  @GetMapping("/isolation")
  List<String> isolation() {
    return List.of();
  }

  @PostMapping("/race")
  ResponseEntity<byte[]> race(@RequestBody byte[] raw) throws Exception {
    Map<?, ?> body = (Map<?, ?>) parse(raw);
    String name = (String) body.get("write");
    return json(
        ofSeats.containsKey(name)
            ? race(
                Rows.of(MvSeat.TYPE, database),
                id -> Map.of("id", id, "note", "free", "state", "open"),
                rows -> rows.update(Map.of("id", 1, "state", "sold")),
                Boolean.TRUE.equals(body.get("move")),
                ofSeats.get(name))
            : race(
                Rows.of(MvRoom.TYPE, database.ofAll()),
                id -> Map.of("id", id, "note", "free", "tenantId", "a", "code", "r" + id),
                // (past the library, which lets nobody change the owner of a row)
                rows -> new Tables(database).set(table(MvRoom.TYPE), 1, "tenantId", "b"),
                Boolean.TRUE.equals(body.get("move")),
                ofRooms.get(name)));
  }

  private <T extends AtModel> Map<String, Object> race(
      Rows<T> rows, IntFunction<Map<String, Object>> row, Consumer<Rows<T>> move, boolean moves,
      Supplier<Map<String, Object>> write)
      throws Exception {
    rows.removeMany(Map.of());
    rows.insert(row.apply(1));
    rows.insert(row.apply(2));
    CountDownLatch isMoved = new CountDownLatch(1);
    CompletableFuture<Long> commit =
        CompletableFuture.supplyAsync(
            () ->
                database.transaction(
                    () -> {
                      if (moves) {
                        move.accept(rows);
                      }
                      isMoved.countDown();
                      try {
                        Thread.sleep(400);
                      } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                      }
                      return System.nanoTime();
                    }));
    if (!isMoved.await(20, TimeUnit.SECONDS)) {
      throw new IllegalStateException("The row was not moved");
    }
    Map<String, Object> out = new LinkedHashMap<>();
    long started = System.nanoTime();
    try {
      out.put("result", database.transaction(write));
    } catch (RequestException e) {
      if (e.status() == 409) {
        // (how Java says that the version is another one)
        out.put("result", Map.of("matchedCount", 0));
      } else {
        out.put("error", e.body());
      }
    }
    long ended = System.nanoTime();
    long committed = commit.get(20, TimeUnit.SECONDS);
    out.put("startedBeforeCommit", started < committed);
    out.put("endedAfterCommit", ended > committed);
    out.put("row", rows.first(Map.of("id", 1)).map(AtModel::toMap).orElse(null));
    out.put("other", rows.first(Map.of("id", 2)).map(AtModel::toMap).orElse(null));
    return out;
  }
}
