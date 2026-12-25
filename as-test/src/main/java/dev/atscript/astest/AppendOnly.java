package dev.atscript.astest;

import com.mongodb.client.MongoClient;
import dev.atscript.astest.models.AoEntry;
import dev.atscript.astest.models.RvItem;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.db.Take;
import dev.atscript.spring.AtTableController;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.PostMapping;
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

    private static String codeOf(Runnable write) {
      try {
        write.run();
        return "written";
      } catch (RequestException e) {
        return String.valueOf(e.body().get("code"));
      }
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
}
