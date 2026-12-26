package dev.atscript.astest;

import com.mongodb.client.MongoClient;
import dev.atscript.astest.models.AoEntry;
import dev.atscript.astest.models.CxRow;
import dev.atscript.astest.models.RvCounted;
import dev.atscript.astest.models.RvItem;
import dev.atscript.db.Database;
import dev.atscript.db.DatabaseException;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.db.Take;
import dev.atscript.spring.AtTableController;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Rows that are inserted and never changed, and a rule in the database. */
final class AppendOnly {
  private AppendOnly() {}

  @Primary
  @RestController
  @RequestMapping("/db/ao-entries")
  static class AoEntryController extends AtTableController<AoEntry> {
    private final Database database;
    private final Rows<AoEntry> rows;

    AoEntryController(Database database) {
      super(AoEntry.TYPE, database);
      this.database = database;
      this.rows = Rows.of(AoEntry.TYPE, database);
    }

    /** Every call that would change or remove a row, and what it answers. */
    @PostMapping("/fixture/writes")
    Map<String, Object> writes() {
      Map<String, Object> patch = Map.of("id", 1, "note", "x");
      Tables tables = new Tables(database);
      Map<String, Runnable> calls = new LinkedHashMap<>();
      calls.put("update", () -> rows.update(patch));
      calls.put("increment", () -> rows.update(Map.of("id", 1, "accountId", Map.of("$inc", 1))));
      calls.put("updateAsClient", () -> tables.update(rows.table(), patch));
      calls.put("updateMany", () -> rows.updateMany(Map.of("id", 1), Map.of("note", "x")));
      calls.put("updateSome", () -> rows.updateMany(Map.of(), Map.of("note", "x"), Take.first(1)));
      calls.put("replace", () -> rows.replace(rows.first(Map.of("id", 1)).orElseThrow()));
      calls.put("touch", () -> rows.touch(List.of(Map.of("id", 1))));
      calls.put("removeMany", () -> rows.removeMany(Map.of("id", 1)));
      calls.put("removeAll", () -> rows.removeMany(Map.of()));
      calls.put(
          "inTransaction", () -> database.transaction(() -> rows.removeMany(Map.of("id", 1))));
      Map<String, Object> out = new LinkedHashMap<>();
      calls.forEach((name, call) -> out.put(name, codeOf(call)));
      return out;
    }
  }

  private static String codeOf(Runnable write) {
    try {
      write.run();
      return "written";
    } catch (RequestException e) {
      return String.valueOf(e.body().get("code"));
    }
  }

  @Primary
  @RestController
  @RequestMapping("/db/rv-items")
  static class RvItemController extends AtTableController<RvItem> {
    private final Database database;
    private final Rows<RvItem> rows;
    private final ObjectProvider<MongoClient> client;

    RvItemController(Database database, ObjectProvider<MongoClient> client) {
      super(RvItem.TYPE, database);
      this.database = database;
      this.rows = Rows.of(RvItem.TYPE, database);
      this.client = client;
    }

    /** Puts a rule into the database that refuses a negative {@code qty}. */
    @PostMapping("/fixture/rule")
    Map<String, Object> rule() {
      new Tables(database).refuseNegative(rows.table(), "qty", "rv:negative", client.getIfAvailable());
      return Map.of("ok", true);
    }

    /** A write in a transaction that the rule refuses: what the code sees, and the rows after it. */
    @PostMapping("/fixture/caught")
    Map<String, Object> caught() {
      Map<String, Object> out = new LinkedHashMap<>();
      try {
        database.transaction(
            () -> {
              rows.insert(Map.of("id", 10, "qty", 1));
              return rows.insert(Map.of("id", 11, "qty", -1));
            });
      } catch (RequestException e) {
        out.put("code", e.body().get("code"));
        out.put("message", e.getMessage());
        out.put("cause", e.getCause() != null);
      }
      out.put("ids", new Tables(database).all(rows.table()).stream().map(row -> row.get("id")).toList());
      return out;
    }
  }

  /** A trigger of the database that writes elsewhere. */
  @Primary
  @RestController
  @RequestMapping("/db/rv-counted")
  static class RvCountedController extends AtTableController<RvCounted> {
    private final Tables tables;

    RvCountedController(Database database) {
      super(RvCounted.TYPE, database);
      this.tables = new Tables(database);
    }

    @PostMapping("/fixture/audit")
    Map<String, Object> audit() {
      tables.audit(Fixtures.table(RvCounted.TYPE));
      return Map.of("ok", true);
    }

    @PostMapping("/fixture/audited")
    Map<String, Object> audited() {
      return Map.of("rows", tables.audited());
    }
  }

  /** Code that catches an error inside of a transaction. */
  @Primary
  @RestController
  @RequestMapping("/db/cx-rows")
  static class CxRowController extends AtTableController<CxRow> {
    private final Database database;
    private final Rows<CxRow> rows;

    CxRowController(Database database) {
      super(CxRow.TYPE, database);
      this.database = database;
      this.rows = Rows.of(CxRow.TYPE, database);
    }

    private void insert(int id, String note) {
      rows.insert(Map.of("id", id, "note", note));
    }

    private void reset() {
      rows.removeMany(Map.of());
      insert(1, "a");
      insert(2, "b");
    }

    private List<Object> all() {
      return rows.find(Map.of(), Take.ALL.by("id")).stream()
          .<Object>map(row -> List.of(row.toMap().get("id"), row.toMap().get("note")))
          .toList();
    }

    private static void swallowed(Runnable write) {
      try {
        write.run();
      } catch (RequestException | DatabaseException e) {
        // (as the application does)
      }
    }

    private String outcome(Runnable work) {
      try {
        return codeOf(
            () ->
                database.transaction(
                    () -> {
                      work.run();
                      return null;
                    }));
      } catch (DatabaseException e) {
        return "failed";
      }
    }

    @PostMapping("/fixture/swallow")
    Map<String, Object> swallow(@RequestBody Map<String, Object> body) {
      reset();
      String outcome =
          outcome(
              () -> {
                insert(3, "before");
                swallowed(() -> insert(1, "again"));
                if (Boolean.TRUE.equals(body.get("after"))) {
                  insert(4, "after");
                }
              });
      return Map.of("outcome", outcome, "rows", all());
    }

    /** Two transactions lock two rows crosswise. */
    @PostMapping("/fixture/deadlock")
    Map<String, Object> deadlock(@RequestBody Map<String, Object> body) {
      reset();
      CountDownLatch locked = new CountDownLatch(2);
      List<CompletableFuture<String>> both =
          List.of(1, 2).stream()
              .map(
                  own ->
                      CompletableFuture.supplyAsync(
                          () -> outcome(() -> cross(own, locked, body.get("after")))))
              .toList();
      return Map.of("outcomes", both.stream().map(CompletableFuture::join).toList(), "rows", all());
    }

    private void cross(int own, CountDownLatch locked, Object after) {
      String note = "by " + own;
      rows.update(Map.of("id", own, "note", note));
      locked.countDown();
      try {
        locked.await();
      } catch (InterruptedException e) {
        throw new IllegalStateException(e);
      }
      swallowed(() -> rows.update(Map.of("id", 3 - own, "note", note)));
      if (Boolean.TRUE.equals(after)) {
        swallowed(() -> insert(10 + own, note));
      }
    }
  }
}
