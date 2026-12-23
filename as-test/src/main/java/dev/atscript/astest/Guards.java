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
import java.util.Map;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose writes are checked, as headers say. */
final class Guards {
  private Guards() {}

  /** {@code x-guard} says what happens to a write. */
  abstract static class Guarded<T extends AtModel> extends AtTableController<T> {
    private final Tables tables;

    Guarded(AtType<T> type, Database database) {
      super(type, database);
      this.tables = new Tables(database);
    }

    abstract void enrich(Map<String, Object> row);

    @Override
    protected WriteRules writeRules() {
      String mode = Request.header("x-guard") == null ? "none" : Request.header("x-guard");
      return new WriteRules() {
        @Override
        public Map<String, Object> incoming(WriteAction action, Map<String, Object> row) {
          if (mode.equals("enrich")) {
            enrich(row);
          }
          return row;
        }

        @Override
        public Check check() {
          return switch (mode) {
            case "throw-403" ->
                written -> {
                  throw Request.refusal(403, "guard rejected");
                };
            case "write-then-throw" ->
                written -> {
                  audit();
                  throw Request.refusal(409, "guard rejected after audit write");
                };
            case "audit" -> written -> audit();
            case "reject-last" ->
                written -> {
                  if (written.rows().size() > 1) {
                    throw Request.refusal(403, "guard rejected the last item");
                  }
                };
            default -> null;
          };
        }
      };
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

  /** {@code x-check-tenant}: every written row must be of that tenant. */
  @RestController
  @RequestMapping("/db/sc-owners")
  static class ScOwnerController extends AtTableController<ScOwner> {
    ScOwnerController(Database database) {
      super(ScOwner.TYPE, database);
    }

    @Override
    protected WriteRules writeRules() {
      String tenant = Request.header("x-check-tenant");
      return new WriteRules() {
        @Override
        public Check check() {
          return tenant == null
              ? null
              : written -> {
                if (written.matching(Map.of("tenant", tenant)) != written.rows().size()) {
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
