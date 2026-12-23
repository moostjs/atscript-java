package dev.atscript.astest;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Tables;
import dev.atscript.db.WriteAction;
import dev.atscript.db.WriteRules;
import dev.atscript.spring.AtTableController;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Primary;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose writes are checked, as headers say. */
final class Guards {
  private Guards() {}

  /** {@code x-guard} says what happens to a write. */
  abstract static class Guarded<T extends AtModel> extends AtTableController<T> {
    private final Tables tables;
    private final AtType<T> type;
    private int calls;
    private Map<String, Object> last = Map.of();

    Guarded(AtType<T> type, Database database) {
      super(type, database);
      this.type = type;
      this.tables = new Tables(database);
    }

    abstract void enrich(Map<String, Object> row);

    @Override
    protected WriteRules writeRules() {
      String mode = mode();
      return new WriteRules() {
        @Override
        public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
          if (mode.equals("return-undefined")) {
            throw Request.refusal(500, "Not saved");
          }
          if (mode.equals("return-error")) {
            throw Request.refusal(422, "hook returned error");
          }
          if (mode.equals("enrich")) {
            enrich(row);
          }
          return row;
        }

        @Override
        public Check check() {
          return written -> {
            told(Map.of("kind", "write", "action", name(written)));
            if (mode.equals("reject-last") && written.rows().size() > 1) {
              throw Request.refusal(403, "guard rejected the last item");
            }
            act(mode);
          };
        }
      };
    }

    /** (nothing asks the rules about a row that goes: the method is overridden, as any other) */
    @Override
    public ResponseEntity<byte[]> remove(@PathVariable("id") String id) {
      return tables.transaction(
          () -> {
            Map<String, Object> told = new HashMap<>(Map.of("kind", "remove", "id", id));
            told.put("current", id.matches("\\d+") ? current(id) : null);
            if (id.matches("\\d+")) {
              told(told);
              act(mode());
            }
            return super.remove(id);
          });
    }

    @Override
    public ResponseEntity<byte[]> removeByKey(HttpServletRequest request) {
      return tables.transaction(
          () -> {
            told(Map.of("kind", "remove"));
            act(mode());
            return super.removeByKey(request);
          });
    }

    private Object current(String id) {
      List<?> rows =
          (List<?>) tables.query(AtTable.of(type.node()), Map.of("id", Long.valueOf(id)), Map.of());
      return rows.isEmpty() ? null : rows.get(0);
    }

    private static String mode() {
      return Request.header("x-guard") == null ? "none" : Request.header("x-guard");
    }

    private synchronized void told(Map<String, Object> what) {
      calls++;
      last = what;
    }

    private void act(String mode) {
      switch (mode) {
        case "throw-403" -> throw Request.refusal(403, "guard rejected");
        case "write-then-throw" -> {
          audit();
          throw Request.refusal(409, "guard rejected after audit write");
        }
        case "audit" -> audit();
        default -> {}
      }
    }

    @GetMapping("/guard-capture")
    synchronized Map<String, Object> captured() {
      return Map.of("calls", calls, "last", last);
    }

    private void audit() {
      tables.insert(
          AtTable.of(Tag.TYPE.node()), Map.of("name", "audit-" + Request.header("x-guard-marker")));
    }
  }

  @RestController
  @RequestMapping("/db/guarded-tasks")
  static class GuardedTaskController extends Guarded<Task> {
    GuardedTaskController(Database database) {
      super(Task.TYPE, database);
    }

    @Override
    void enrich(Map<String, Object> row) {
      row.put("priority", "guarded");
    }
  }

  @RestController
  @RequestMapping("/db/guarded-versioned-tasks")
  static class GuardedVersionedTaskController extends Guarded<VersionedTask> {
    GuardedVersionedTaskController(Database database) {
      super(VersionedTask.TYPE, database);
    }

    @Override
    void enrich(Map<String, Object> row) {
      row.put("title", "guarded");
    }
  }

  @RestController
  @RequestMapping("/db/ic-items")
  static class IcItemController extends AtTableController<IcItem> {
    IcItemController(Database database) {
      super(IcItem.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      return new WriteRules() {
        @Override
        public void allow(WriteAction action) {
          String query = Request.current().getQueryString();
          if (Request.header("x-deny-ignore") != null
              && action == WriteAction.INSERT
              && query != null
              && query.contains("onConflict=ignore")) {
            throw Request.refusal(403, "onConflict refused");
          }
        }

        @Override
        public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
          if (row.get("name") != null && row.get("name").equals(Request.header("x-forbid-name"))) {
            throw Request.refusal(403, "guard rejected a row");
          }
          return row;
        }
      };
    }
  }

  /** The name the tests know a write by. */
  private static String name(WriteRules.Written written) {
    String name = written.action().name().toLowerCase(Locale.ROOT);
    return written.rows().size() > 1 ? name + "Many" : name;
  }

  /** {@code x-check-tenant}: every written row must be of that tenant. */
  @RestController
  @RequestMapping("/db/sc-owners")
  static class ScOwnerController extends AtTableController<ScOwner> {
    private final List<Map<String, Object>> checks = new CopyOnWriteArrayList<>();

    @GetMapping("/check-capture")
    Map<String, Object> checked() {
      return Map.of("calls", checks.size(), "all", checks);
    }

    ScOwnerController(Database database) {
      super(ScOwner.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      String tenant = Request.header("x-check-tenant");
      return new WriteRules() {
        @Override
        public Check check() {
          return written -> {
            checks.add(
                Map.of(
                    "action", name(written),
                    "filters", written.rows(),
                    "transactional", true,
                    "visible", written.matching(Map.of())));
            if (tenant != null
                && written.matching(Map.of("tenant", tenant)) != written.rows().size()) {
              throw Request.refusal(403, "row leaves your tenant");
            }
          };
        }
      };
    }
  }

  // ── Answers with the stored row ───────────────────────────────────────────

  abstract static class Notes extends AtTableController<IrNote> {
    Notes(Database database) {
      super(IrNote.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      // (asked again for the stored row an insert answers with)
      HttpServletRequest request = Request.current();
      boolean inserts =
          request.getMethod().equals("POST") && request.getAttribute("inserts") == null;
      request.setAttribute("inserts", true);
      Traces.add("prepare", "endpoint", inserts ? "insert" : "one");
      if (inserts || Request.endpoint().equals("meta")) {
        return ReadRules.ALL;
      }
      if (Request.header("x-deny-read") != null) {
        throw Request.refusal(403, "no read grant");
      }
      if (Request.header("x-fail-read") != null) {
        throw new IllegalStateException("read store down");
      }
      return Rules.of(Rules.without("secret"), Rules.scope("tenant", "x-tenant"));
    }
  }

  @RestController
  @RequestMapping("/db/ir-notes-plain")
  static class IrNotesPlainController extends Notes {
    IrNotesPlainController(Database database) {
      super(database);
    }
  }

  @Primary
  @RestController
  @RequestMapping("/db/ir-notes")
  static class IrNotesController extends Notes {
    IrNotesController(Database database) {
      super(database);
    }

    @Override
    protected boolean returnsStored() {
      return true;
    }
  }

  @Primary
  @RestController
  @RequestMapping("/db/ir-pairs")
  static class IrPairsController extends AtTableController<IrPair> {
    IrPairsController(Database database) {
      super(IrPair.TYPE, database);
    }

    @Override
    protected boolean returnsStored() {
      return true;
    }
  }
}
