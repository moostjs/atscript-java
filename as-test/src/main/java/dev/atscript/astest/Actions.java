package dev.atscript.astest;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRules;
import dev.atscript.db.ActionRun;
import dev.atscript.db.ActionTarget;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.TableAction.Level;
import dev.atscript.db.Tables;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtClientAction;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables with actions. */
final class Actions {
  private Actions() {}

  /** Rows of the tenant of {@code x-tenant}, without the fields {@code x-hide} names. */
  abstract static class Scoped<T extends AtModel> extends AtTableController<T> {
    Scoped(AtType<T> type, Database database) {
      super(type, database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("tenant", "x-tenant"));
    }
  }

  /** Actions are for the rows {@code x-scope} describes. */
  abstract static class Jobs<T extends AtModel> extends AtTableController<T> {
    Jobs(AtType<T> type, Database database) {
      super(type, database);
    }

    @Override
    protected ReadRules rules() {
      if (Request.header("x-deny") != null) {
        throw Request.refusal(403, "denied by prepareRequest");
      }
      return Rules.of(
          Rules.scope("tenant", "x-tenant"),
          Request.reads() ? Rules.scope("tenant", "x-read-tenant") : null,
          Request.reads() && !Request.endpoint().equals("one") ? null : Request.json("x-one"));
    }

    @Override
    protected ActionRules actionRules() {
      return new ActionRules() {
        @Override
        public boolean allows(String action) {
          return !Request.list("x-deny-actions").contains(action);
        }

        @Override
        public Map<String, Object> scope(String action) {
          List<String> scoped = Request.list("x-scope-actions");
          if (!scoped.isEmpty() && !scoped.contains(action)) {
            return null;
          }
          String owner = Request.header("x-scope-owner");
          Map<String, Object> scope =
              owner == null ? Request.json("x-scope") : Map.of("owner", owner);
          Map<String, Object> one = Request.json("x-one");
          return one == null || scope == null ? scope : Map.of("$and", List.of(scope, one));
        }
      };
    }
  }

  @RestController
  @RequestMapping("/db/rs-orders")
  static class RsOrderController extends AtTableController<RsOrder> {
    RsOrderController(Database database) {
      super(RsOrder.TYPE, database);
    }

    @PostMapping("/actions/ship")
    @AtAction(value = "ship", label = "Ship", fields = "status")
    Map<String, Object> ship(@ActionId long id) {
      return Map.of("message", "shipped " + id);
    }

    @PostMapping("/actions/archive")
    @AtAction(value = "archive", label = "Archive", fields = {"status", "locked"})
    Map<String, Object> archive(@ActionId List<Long> ids) {
      return Map.of("message", "archived " + joined(ids));
    }

    @PostMapping("/actions/archive-skip")
    @AtAction(value = "archiveSkip", label = "Archive (skip disabled)", fields = {"status", "locked"}, skipRefused = true)
    Map<String, Object> archiveSkip(@ActionId List<Long> ids) {
      return Map.of("message", "archived " + joined(ids));
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close", fields = "status")
    Map<String, Object> close(@ActionId long id) {
      return Map.of("message", "closed " + id);
    }

    @AtRefusal("ship")
    String shipRefused(ActionRow row) {
      return switch (row.string("status")) {
        case "shipped" -> "Order already shipped";
        case "archived" -> "Order is archived";
        case "cancelled" -> "";
        default -> null;
      };
    }

    @AtRefusal({"archive", "archiveSkip"})
    String archiveRefused(ActionRow row) {
      if (Boolean.TRUE.equals(row.bool("locked"))) {
        return "Locked";
      }
      return switch (row.string("status")) {
        case "archived" -> "Already archived";
        case "cancelled" -> "";
        default -> null;
      };
    }

    @AtRefusal("close")
    String closeRefused(ActionRow row) {
      return "open".equals(row.string("status")) ? null : "";
    }

    private static String joined(List<Long> ids) {
      return String.join(",", ids.stream().map(String::valueOf).toList());
    }
  }

  @RestController
  @RequestMapping("/db/rs-shipments")
  static class RsShipmentController extends AtTableController<RsShipment> {
    RsShipmentController(Database database) {
      super(RsShipment.TYPE, database);
    }

    @PostMapping("/actions/send")
    @AtAction(value = "send", label = "Send", fields = "to.country")
    Map<String, Object> send(@ActionId long id) {
      return Map.of("message", "sent " + id);
    }

    @PostMapping("/actions/send-many")
    @AtAction(value = "sendMany", label = "Send", fields = "to.country")
    Map<String, Object> sendMany(@ActionId List<Long> ids) {
      return Map.of("message", "sent " + RsOrderController.joined(ids));
    }

    @AtRefusal({"send", "sendMany"})
    String refused(ActionRow row) {
      return "XX".equals(row.string("to.country")) ? "" : null;
    }
  }

  @RestController
  @RequestMapping("/db/sc-tickets")
  static class ScTicketController extends Scoped<ScTicket> {
    ScTicketController(Database database) {
      super(ScTicket.TYPE, database);
    }

    @Override
    protected ActionRules actionRules() {
      return new ActionRules() {
        @Override
        public boolean allows(String action) {
          return !action.equals("resolve") || Request.header("x-deny-form") == null;
        }
      };
    }

    @PostMapping("/actions/touch")
    @AtAction(value = "touch", label = "Touch")
    Map<String, Object> touch(@ActionId long id) {
      return Map.of("touched", id);
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek")
    Map<String, Object> peek(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/inspect")
    @AtAction(value = "inspect", label = "Inspect", fields = {"status", "internal"})
    Map<String, Object> inspect(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/bulk-skip")
    @AtAction(value = "bulkSkip", label = "Bulk (skip)", skipRefused = true)
    Map<String, Object> bulkSkip(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/bulk-rows")
    @AtAction(value = "bulkRows", label = "Bulk rows", skipRefused = true)
    Map<String, Object> bulkRows(List<ActionRow> rows) {
      return Map.of("rows", rows.stream().map(Tables::values).toList());
    }

    @PostMapping("/actions/bulk-gated")
    @AtAction(value = "bulkGated", label = "Bulk gated", fields = "status")
    Map<String, Object> bulkGated(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/capped")
    @AtAction(value = "capped", label = "Capped", maxIds = 3)
    Map<String, Object> capped(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/resolve")
    @AtAction(value = "resolve", label = "Resolve")
    Map<String, Object> resolve(@ActionId long id, @ActionInput ScResolveForm input) {
      return Map.of("resolved", id, "reason", input.reason());
    }

    @AtRefusal("inspect")
    String inspectRefused(ActionRow row) {
      return "block".equals(row.string("internal")) ? "Blocked internally" : null;
    }

    @AtRefusal("bulkGated")
    String bulkGatedRefused(ActionRow row) {
      return "locked".equals(row.string("status")) ? "Locked" : null;
    }
  }

  @RestController
  @RequestMapping("/db/sc-jobs")
  static class ScJobController extends Jobs<ScJob> {
    ScJobController(Database database) {
      super(ScJob.TYPE, database);
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve")
    Map<String, Object> approve(@ActionId long id) {
      return Map.of("approved", id);
    }

    @PostMapping("/actions/archive")
    @AtAction(value = "archive", label = "Archive")
    Map<String, Object> archive(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/reopen")
    @AtAction(value = "reopen", label = "Reopen", fields = "status")
    Map<String, Object> reopen(@ActionId long id) {
      return Map.of("reopened", id);
    }

    @PostMapping("/actions/probe")
    @AtAction(value = "probe", label = "Probe", fields = "status")
    Map<String, Object> probe(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek", fields = "secret")
    Map<String, Object> peek(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/bulk-reopen")
    @AtAction(value = "bulkReopen", label = "Bulk reopen", fields = "status")
    Map<String, Object> bulkReopen(List<ActionRow> rows) {
      return Map.of("ids", rows.stream().map(row -> row == null ? "" : row.id().get("id")).toList());
    }

    @PostMapping("/actions/export")
    @AtAction(value = "export", label = "Export")
    Map<String, Object> export() {
      return Map.of("exported", true);
    }

    @AtRefusal({"reopen", "bulkReopen"})
    String reopenRefused(ActionRow row) {
      return "open".equals(row.string("status")) ? "Already open" : null;
    }
  }

  @RestController
  @RequestMapping("/db/sc-job-lines")
  static class ScJobLineController extends Jobs<ScJobLine> {
    ScJobLineController(Database database) {
      super(ScJobLine.TYPE, database);
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve")
    Map<String, Object> approve(@ActionId Map<String, Object> id) {
      return Map.of("approved", List.of(id.get("jobId"), id.get("lineNo")));
    }

    @PostMapping("/actions/reopen")
    @AtAction(value = "reopen", label = "Reopen", fields = "status")
    Map<String, Object> reopen(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<Map<String, Object>> ids) {
      return Map.of("ids", ids.stream().map(id -> List.of(id.get("jobId"), id.get("lineNo"))).toList());
    }

    @AtRefusal("reopen")
    String reopenRefused(ActionRow row) {
      return "open".equals(row.string("status")) ? "Already open" : null;
    }
  }

  @RestController
  @RequestMapping("/db/sc-handles")
  static class ScHandleController extends Jobs<ScHandle> {
    ScHandleController(Database database) {
      super(ScHandle.TYPE, database);
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve")
    Map<String, Object> approve(@ActionId String id) {
      return Map.of("approved", id);
    }

    @PostMapping("/actions/archive")
    @AtAction(value = "archive", label = "Archive")
    Map<String, Object> archive(ActionRow row) {
      return Map.of("row", Tables.values(row));
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<String> ids) {
      return Map.of("ids", ids);
    }
  }

  @RestController
  @RequestMapping("/db/sc-badges")
  static class ScBadgeController extends Jobs<ScBadge> {
    ScBadgeController(Database database) {
      super(ScBadge.TYPE, database);
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve")
    Map<String, Object> approve(@ActionId Map<String, Object> id) {
      return Map.of("approved", id);
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<Map<String, Object>> ids) {
      return Map.of("ids", ids);
    }
  }

  @RestController
  @RequestMapping("/db/at-issues")
  static class AtIssueController extends AtTableController<AtIssue> {
    private final Tables tables;

    AtIssueController(Database database) {
      super(AtIssue.TYPE, database);
      this.tables = new Tables(database);
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("status", "x-overlay-status"));
    }

    /** Issues of open tickets of the caller's team: there is no relation to say so. */
    @Override
    protected ActionRules actionRules() {
      String team = Request.header("x-team");
      if (team == null) {
        return ActionRules.ALL;
      }
      return new ActionRules() {
        @Override
        public Map<String, Object> scope(String action) {
          List<String> scoped = Request.list("x-scoped");
          if (!scoped.isEmpty() && !scoped.contains(action)) {
            return null;
          }
          if (Request.header("x-scope-throw") != null) {
            throw Request.refusal(403, "scope refused");
          }
          List<Object> keys = new ArrayList<>();
          for (Map<String, Object> ticket : tables.all(AtTable.of(AtTicket.TYPE.node()))) {
            if (team.equals(ticket.get("teamId")) && "open".equals(ticket.get("status"))) {
              keys.add(ticket.get("key"));
            }
          }
          return Map.of("ticketKey", Map.of("$in", keys));
        }
      };
    }

    @PostMapping("/actions/resolve")
    @AtAction(value = "resolve", label = "Resolve", fields = "status")
    Map<String, Object> resolve(@ActionId long id) {
      return Map.of("resolved", id);
    }

    @PostMapping("/actions/comment")
    @AtAction(value = "comment", label = "Comment")
    Map<String, Object> comment(ActionRow row) {
      return Map.of("commented", row.id().get("id"));
    }

    @PostMapping("/actions/bulk-resolve")
    @AtAction(value = "bulkResolve", label = "Bulk resolve", fields = "status")
    Map<String, Object> bulkResolve(@ActionId List<Long> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/bulk-resolve-skip")
    @AtAction(value = "bulkResolveSkip", label = "Bulk resolve (skip)", fields = "status", skipRefused = true)
    Map<String, Object> bulkResolveSkip(@ActionId List<Long> ids, ActionRun run) {
      return Map.of("ids", ids, "summary", run.summary());
    }

    @PostMapping("/actions/export")
    @AtAction(value = "export", label = "Export")
    Map<String, Object> export() {
      return Map.of("exported", true);
    }

    @AtRefusal({"resolve", "bulkResolve", "bulkResolveSkip"})
    String resolveRefused(ActionRow row) {
      return "done".equals(row.string("status")) ? "Already done" : null;
    }
  }

  @RestController
  @RequestMapping("/db/qt-issues")
  static class QtIssueController extends AtTableController<QtIssue> {
    private final Tables tables;

    QtIssueController(Database database) {
      super(QtIssue.TYPE, database);
      this.tables = new Tables(database);
    }

    @Override
    protected ReadRules rules() {
      boolean reads = Request.reads();
      if (Request.header("x-deny-read") != null && Request.endpoint().equals("query")) {
        throw Request.refusal(403, "no read grant");
      }
      boolean acts = Request.endpoint().equals("action");
      ReadRules rules =
          Rules.of(
              path ->
                  !Request.names("x-hide", path)
                      && !(reads && Request.names("x-read-hide", path))
                      && !(acts && Request.names("x-action-hide", path)),
              reads ? Rules.scope("team", "x-read-team") : null,
              acts ? Rules.scope("team", "x-action-team") : null);
      return Rules.of(
          rules,
          (kind, controls) ->
              Request.header("x-no-search") != null && controls.containsKey("$search")
                  ? "Search is not allowed for this caller"
                  : null);
    }

    @Override
    protected ActionRules actionRules() {
      List<Long> denied = Request.list("x-scope-deny").stream().map(Long::valueOf).toList();
      return new ActionRules() {
        @Override
        public Map<String, Object> scope(String action) {
          return denied.isEmpty() ? null : Map.of("id", Map.of("$nin", denied));
        }
      };
    }

    @PostMapping("/actions/close")
    @AtAction(
        value = "close", label = "Close", fields = "status", queryTarget = true, maxRows = 50,
        batchSize = 2)
    Map<String, Object> close(ActionTarget issues) {
      String fails = Request.header("x-fail-id");
      String throwsAt = Request.header("x-throw-on-batch");
      String moved = Request.header("x-move-after-first");
      Traces.add("handler", "action", "close", "matched", issues.matched());
      int n = 0;
      for (List<ActionRow> batch : issues.batches()) {
        n++;
        Traces.add(
            "batch",
            "ids", batch.stream().map(row -> row.id().get("id")).toList(),
            "rows", batch.stream().map(Tables::values).toList());
        if (throwsAt != null && n == Integer.parseInt(throwsAt)) {
          throw Request.refusal(503, "backend down");
        }
        for (ActionRow issue : batch) {
          if (String.valueOf(issue.id().get("id")).equals(fails)) {
            issues.fail(issue, "handler refused");
          } else {
            tables.update(issues(), Map.of("id", issue.id().get("id"), "status", "closed"));
          }
        }
        if (n == 1 && moved != null) {
          tables.update(issues(), Map.of("id", Long.valueOf(moved), "team", "z"));
        }
      }
      return issues.summary();
    }

    private static AtTable issues() {
      return AtTable.of(QtIssue.TYPE.node());
    }

    @PostMapping("/actions/archive")
    @AtAction(value = "archive", label = "Archive", fields = "status", queryTarget = true)
    Map<String, Object> archive(@ActionId List<Long> ids, ActionRun run) {
      Traces.add("handler", "action", "archive", "ids", ids);
      return Map.of("ids", ids, "summary", run.summary());
    }

    @PostMapping("/actions/archive-skip")
    @AtAction(value = "archiveSkip", label = "Archive (skip)", fields = "status", skipRefused = true, queryTarget = true, maxRows = 5)
    Map<String, Object> archiveSkip(@ActionId List<Long> ids, ActionRun run) {
      Traces.add("handler", "action", "archiveSkip", "ids", ids);
      return Map.of("ids", ids, "summary", run.summary());
    }

    @PostMapping("/actions/archive-small")
    @AtAction(value = "archiveSmall", label = "Archive (small)", maxIds = 3, queryTarget = true)
    Map<String, Object> archiveSmall(@ActionId List<Long> ids) {
      Traces.add("handler", "action", "archiveSmall", "ids", ids);
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/touch")
    @AtAction(value = "touch", label = "Touch")
    Map<String, Object> touch(@ActionId List<Long> ids) {
      Traces.add("handler", "action", "touch", "ids", ids);
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek")
    Map<String, Object> peek(@ActionId long id) {
      return Map.of("peeked", id);
    }

    @AtRefusal({"close", "archive", "archiveSkip"})
    String closeRefused(ActionRow row) {
      return "closed".equals(row.string("status")) ? "Already closed" : null;
    }
  }

  @RestController
  @RequestMapping("/db/rr-gate-tickets")
  static class RrGateController extends AtTableController<RrTicket> {
    RrGateController(Database database) {
      super(RrTicket.TYPE, database);
    }

    @Override
    protected ActionRules actionRules() {
      Map<String, Object> tenant = Rules.scope("tenant", "x-scope-tenant");
      return new ActionRules() {
        @Override
        public Map<String, Object> scope(String action) {
          return tenant;
        }
      };
    }

    @PostMapping("/actions/peek")
    @AtAction(value = "peek", label = "Peek")
    Map<String, Object> peek(@ActionId Map<String, Object> id) {
      return Map.of("peeked", id);
    }

    @PostMapping("/actions/comment")
    @AtAction(value = "comment", label = "Comment")
    Map<String, Object> comment(ActionRow row) {
      return Map.of("commented", row.id().get("id"));
    }

    @PostMapping("/actions/bulk")
    @AtAction(value = "bulk", label = "Bulk")
    Map<String, Object> bulk(@ActionId List<Map<String, Object>> ids) {
      return Map.of("ids", ids);
    }

    @PostMapping("/actions/bulk-rows")
    @AtAction(value = "bulkRows", label = "Bulk rows")
    Map<String, Object> bulkRows(List<ActionRow> rows) {
      return Map.of("ids", rows.stream().map(row -> row == null ? "" : row.id().get("id")).toList());
    }
  }

  @AtClientAction(
      value = "archive", label = "Archive", level = Level.TABLE, description = "Archive every note",
      prompt = {"Archive $1?", "Archive $N notes?"})
  @RestController
  @RequestMapping("/db/in-notes")
  static class InNoteController extends AtTableController<InNote> {
    InNoteController(Database database) {
      super(InNote.TYPE, database);
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close")
    Map<String, Object> close(@ActionId List<Map<String, Object>> ids, @ActionInput InCloseForm input) {
      return Map.of("ok", true);
    }

    @PostMapping("/actions/ship")
    @AtAction(value = "ship", label = "Ship", fields = "title")
    Map<String, Object> ship(@ActionId Map<String, Object> id) {
      return Map.of("ok", true);
    }

    @AtRefusal("ship")
    String shipRefused(ActionRow row) {
      return row.string("title").startsWith("done") ? "Already shipped" : null;
    }
  }

  @RestController
  @RequestMapping("/db/dr-form-host")
  static class DrFormHostController extends AtTableController<DrNote> {
    DrFormHostController(Database database) {
      super(DrNote.TYPE, database);
    }

    @PostMapping("/actions/ship")
    @AtAction(value = "ship", label = "Ship")
    Map<String, Object> ship(@ActionId long id, @ActionInput DrShipForm input) {
      return Map.of("message", "shipped " + id + " via " + input.carrier());
    }

    @PostMapping("/actions/refund")
    @AtAction(value = "refund", label = "Refund")
    Map<String, Object> refund(@ActionId long id, @ActionInput DrRefundForm input) {
      return Map.of("message", "refunded " + id + ": " + input.reason());
    }
  }
}
