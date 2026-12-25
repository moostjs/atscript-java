package dev.atscript.astest;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.DatabaseException;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Tables;
import dev.atscript.spring.AtTableController;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Owners whose delete a child refuses, while other children would go with them. */
@RestController
@RequestMapping("/db/rd-owners")
class RefusedDelete extends AtTableController<RdOwner> {
  private static final Map<String, AtType<?>> REFUSING =
      Map.of("restrict", RdNote.TYPE, "noAction", RdBadge.TYPE, "none", RdInvoice.TYPE);

  private final Database database;
  private final Tables tables;

  RefusedDelete(Database database) {
    super(RdOwner.TYPE, database);
    this.database = database;
    this.tables = new Tables(database);
  }

  private <T extends AtModel> Rows<T> rows(AtType<T> type) {
    return Rows.of(type, database);
  }

  @PostMapping("/fixture/reset")
  Map<String, Object> reset(@RequestBody Map<String, Object> body) {
    for (AtType<?> type :
        List.of(
            RdInvoice.TYPE, RdBadge.TYPE, RdNote.TYPE, RdTask.TYPE, RdProject.TYPE, RdOwner.TYPE)) {
      tables.delete(Fixtures.table(type), Map.of());
    }
    rows(RdOwner.TYPE)
        .insertMany(List.of(Map.of("id", 1, "name", "Ann"), Map.of("id", 2, "name", "Bob")));
    List<?> projects =
        rows(RdProject.TYPE)
            .insertMany(
                List.of(
                    Map.of("title", "a1", "ownerId", 1),
                    Map.of("title", "a2", "ownerId", 1),
                    Map.of("title", "b1", "ownerId", 2)));
    rows(RdTask.TYPE)
        .insertMany(
            List.of(
                Map.of("title", "a1-t", "projectId", projects.get(0), "reviewerId", 2),
                Map.of("title", "b1-t", "projectId", projects.get(2), "reviewerId", 1)));
    tables.insert(Fixtures.table(REFUSING.get(body.get("refusing"))), Map.of("ownerId", 1));
    return Map.of("ok", true);
  }

  /** Deletes in a transaction, which goes on when that is refused; PostgreSQL ends it then. */
  @PostMapping("/fixture/tx-delete")
  Map<String, Object> delete(@RequestBody Map<String, Object> body) {
    Map<String, Object> out = new LinkedHashMap<>();
    try {
      database.transaction(
          () -> {
            out.putAll(refusal(body));
            return null;
          });
    } catch (DatabaseException e) {
      if (!out.containsKey("error")) {
        throw e;
      }
      out.put("ended", true);
    }
    return out;
  }

  private Map<String, Object> refusal(Map<String, Object> body) {
    try {
      return Map.of(
          "deletedCount", rows(RdOwner.TYPE).removeMany(Map.of("id", body.get("id"))));
    } catch (RequestException e) {
      List<Map<String, Object>> errors = new ArrayList<>();
      for (Object error : (List<?>) e.body().get("errors")) {
        Map<?, ?> one = (Map<?, ?>) error;
        errors.add(Map.of("path", one.get("path"), "code", one.get("code")));
      }
      return Map.of("error", Map.of("code", e.body().get("code"), "errors", errors));
    }
  }

  @GetMapping("/fixture/state")
  ResponseEntity<byte[]> state() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("owners", all(RdOwner.TYPE, "id"));
    out.put("projects", all(RdProject.TYPE, "title", "ownerId"));
    out.put("tasks", all(RdTask.TYPE, "title", "reviewerId"));
    out.put("notes", all(RdNote.TYPE, "ownerId"));
    out.put("badges", all(RdBadge.TYPE, "ownerId"));
    out.put("invoices", all(RdInvoice.TYPE, "ownerId"));
    return Fixtures.json(out);
  }

  /** The values of one field, or a list of them for each row; in order of the first one. */
  private List<Object> all(AtType<?> type, String... fields) {
    return tables.all(Fixtures.table(type)).stream()
        .sorted(Comparator.comparing(row -> String.valueOf(row.get(fields[0]))))
        .map(row -> fields.length == 1 ? row.get(fields[0]) : Arrays.stream(fields).map(row::get).toList())
        .toList();
  }
}
