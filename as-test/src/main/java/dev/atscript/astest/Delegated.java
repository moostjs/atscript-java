package dev.atscript.astest;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRow;
import dev.atscript.db.ActionRules;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Tables;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtActionsFrom;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Views that offer the actions of the tables they show. */
final class Delegated {
  private static final String PROBES = "dv-probes";

  private Delegated() {}

  /** What is told of each request to a controller; {@code deny} names the endpoints it refuses. */
  private static void prepare(String name, String endpoint, String deny) {
    Traces.addTo(
        PROBES,
        "prepare",
        "ctrl", name,
        "endpoint", endpoint,
        "principal", principal());
    if (Request.list(deny).contains(endpoint)) {
      throw Request.refusal(403, name + ": " + endpoint + " denied");
    }
  }

  private static Object principal() {
    if (Request.header("x-dv-principal") == null) {
      return null;
    }
    String key = "dv-principal";
    if (Request.current().getAttribute(key) == null) {
      Request.current().setAttribute(key, UUID.randomUUID().getLeastSignificantBits() >>> 16);
    }
    return Request.current().getAttribute(key);
  }

  // ── Tables ────────────────────────────────────────────────────────────────

  abstract static class Source<T extends AtModel> extends AtTableController<T> {
    private final String name;
    final Tables tables;

    Source(AtType<T> type, String name, Database database) {
      super(type, database);
      this.name = name;
      this.tables = new Tables(database);
    }

    @Override
    protected ReadRules rules() {
      boolean own = Request.current().getRequestURI().startsWith("/db/dv-" + name + "/");
      String endpoint = own ? Request.endpoint() : "availableActions";
      prepare(
          name, endpoint.equals("metaActions") ? "availableActions" : endpoint, "x-dv-deny-src");
      return Rules.of(path -> true, Request.json("x-dv-src-filter"));
    }

    @Override
    protected ActionRules actionRules() {
      return new ActionRules() {
        @Override
        public boolean allows(String action) {
          return Request.header("x-dv-src-allow") == null
              || Request.list("x-dv-src-allow").contains(action);
        }

        @Override
        public Map<String, Object> scope(String action) {
          List<String> scoped = Request.list("x-dv-src-scope-actions");
          return scoped.isEmpty() || scoped.contains(action)
              ? Request.json("x-dv-src-scope")
              : null;
        }
      };
    }
  }

  @RestController
  @RequestMapping("/db/dv-issues")
  static class DvIssueController extends Source<DvIssue> {
    DvIssueController(Database database) {
      super(DvIssue.TYPE, "issues", database);
    }

    private void set(long id, String status) {
      tables.update(AtTable.of(DvIssue.TYPE.node()), Map.of("id", id, "status", status));
    }

    @PostMapping("/actions/close")
    @AtAction(value = "close", label = "Close", fields = "status", queryTarget = true, maxRows = 50, batchSize = 2)
    Map<String, Object> close(@ActionId List<Long> ids) {
      Traces.addTo(PROBES, "guard", "ids", ids, "principal", principal());
      String deny = Request.header("x-dv-guard-deny");
      if (deny != null && ids.contains(Long.valueOf(deny))) {
        throw Request.refusal(403, "not owner of " + deny);
      }
      Traces.addTo(PROBES, "close", "ids", ids);
      for (long id : ids) {
        if (String.valueOf(id).equals(Request.header("x-dv-fail-id"))) {
          throw Request.refusal(500, "cannot close " + id);
        }
        set(id, "closed");
      }
      if (Request.header("x-dv-close-also") != null) {
        set(Long.parseLong(Request.header("x-dv-close-also")), "closed");
      }
      return Map.of("closed", ids.size(), "message", "closed " + ids.size());
    }

    @AtRefusal("close")
    String closed(ActionRow row) {
      return "closed".equals(row.string("status")) ? "Already closed" : null;
    }

    @PostMapping("/actions/reopen")
    @AtAction(value = "reopen", label = "Reopen", fields = "status")
    Map<String, Object> reopen(@ActionId long id) {
      set(id, "open");
      return Map.of("reopened", id);
    }

    @AtRefusal("reopen")
    String open(ActionRow row) {
      return "open".equals(row.string("status")) ? "Already open" : null;
    }

    @PostMapping("/actions/comment")
    @AtAction(value = "comment", label = "Comment")
    Map<String, Object> comment(@ActionId long id, @ActionInput DvCommentForm input) {
      return Map.of("commented", id, "text", input.text());
    }

    @PostMapping("/actions/stamp")
    @AtAction(value = "stamp", label = "Stamp", maxIds = 3, queryTarget = true, maxRows = 6, batchSize = 10)
    Map<String, Object> stamp(@ActionId List<Long> ids) {
      Traces.addTo(PROBES, "stamp", "ids", ids);
      return Map.of(
          "stamped", ids,
          "message",
              "stamped " + String.join(",", ids.stream().map(String::valueOf).toList()));
    }

    @PostMapping("/actions/label")
    @AtAction(value = "label", label = "Label", queryTarget = true, batchSize = 2)
    Map<String, Object> label(@ActionId List<Long> ids, @ActionInput DvCommentForm input) {
      Traces.addTo(PROBES, "label", "ids", ids);
      return Map.of("labeled", ids, "message", "labeled " + input.text());
    }

    @PostMapping("/actions/{bucket}/archive")
    @AtAction(value = "archive", label = "Archive", queryTarget = true)
    Map<String, Object> archive(
        @PathVariable("bucket") String bucket, @ActionId List<Long> ids) {
      return Map.of("bucket", bucket, "archived", ids);
    }

    @PostMapping("/actions/purge")
    @AtAction(value = "purge", label = "Purge")
    Map<String, Object> purge() {
      return Map.of("purged", true);
    }
  }

  @RestController
  @RequestMapping("/db/dv-lines")
  static class DvLineController extends Source<DvLine> {
    DvLineController(Database database) {
      super(DvLine.TYPE, "lines", database);
    }

    private static List<Object> pair(Map<String, Object> id) {
      return List.of(id.get("issueId"), id.get("lineNo"));
    }

    @PostMapping("/actions/approve")
    @AtAction(value = "approve", label = "Approve", fields = "status")
    Map<String, Object> approve(@ActionId Map<String, Object> id) {
      return Map.of("approved", pair(id));
    }

    @AtRefusal("approve")
    String approved(ActionRow row) {
      return "approved".equals(row.string("status")) ? "Already approved" : null;
    }

    @PostMapping("/actions/bulk-approve")
    @AtAction(value = "bulkApprove", label = "Bulk approve", queryTarget = true)
    Map<String, Object> bulkApprove(@ActionId List<Map<String, Object>> ids) {
      List<List<Object>> pairs = ids.stream().map(DvLineController::pair).toList();
      Traces.addTo(PROBES, "bulkApprove", "ids", pairs);
      for (Map<String, Object> id : ids) {
        Map<String, Object> patch = new LinkedHashMap<>(id);
        patch.put("status", "approved");
        tables.update(AtTable.of(DvLine.TYPE.node()), patch);
      }
      return Map.of("approved", pairs);
    }
  }

  // ── Views ─────────────────────────────────────────────────────────────────

  abstract static class View<T extends AtModel> extends AtReadOnlyTableController<T> {
    private final String name;

    View(AtType<T> type, String name, Database database) {
      super(type, database);
      this.name = name;
    }

    @Override
    protected ReadRules rules() {
      String uri = Request.current().getRequestURI();
      String endpoint = uri.contains("/delegated-actions/") ? "delegatedAction" : Request.endpoint();
      prepare(
          name, endpoint.equals("metaActions") ? "availableActions" : endpoint, "x-dv-deny-view");
      return Rules.of(
          path -> !Request.names("x-dv-view-hide", path) && !Request.names("x-dv-view-drop", path),
          Request.json("x-dv-view-filter"));
    }
  }

  @RestController
  @RequestMapping("/db/dv-board")
  @AtActionsFrom(DvIssueController.class)
  static class DvBoardController extends View<DvIssueBoard> {
    DvBoardController(Database database) {
      super(DvIssueBoard.TYPE, "board", database);
    }
  }

  @RestController
  @RequestMapping("/db/dv-board-keyed")
  @AtActionsFrom(DvIssueController.class)
  static class DvBoardKeyedController extends View<DvIssueBoardKeyed> {
    DvBoardKeyedController(Database database) {
      super(DvIssueBoardKeyed.TYPE, "keyed", database);
    }

    @PostMapping("/actions/pin")
    @AtAction(value = "pin", label = "Pin")
    Map<String, Object> pin(@ActionId long id) {
      return Map.of("pinned", id);
    }
  }

  @RestController
  @RequestMapping("/db/dv-board-renamed")
  @AtActionsFrom(value = DvIssueController.class, actions = {"close", "comment"})
  static class DvBoardRenamedController extends View<DvIssueBoardRenamed> {
    DvBoardRenamedController(Database database) {
      super(DvIssueBoardRenamed.TYPE, "renamed", database);
    }
  }

  @RestController
  @RequestMapping("/db/dv-ticket-issues")
  @AtActionsFrom(DvIssueController.class)
  static class DvTicketIssuesController extends View<DvTicketIssues> {
    DvTicketIssuesController(Database database) {
      super(DvTicketIssues.TYPE, "ticketIssues", database);
    }
  }

  @RestController
  @RequestMapping("/db/dv-line-board")
  @AtActionsFrom(value = DvLineController.class, ids = {"issueId", "lineNo=line"})
  @AtActionsFrom(value = DvIssueController.class, actions = {"close", "reopen"})
  static class DvLineBoardController extends View<DvLineBoard> {
    DvLineBoardController(Database database) {
      super(DvLineBoard.TYPE, "lineBoard", database);
    }
  }
}
