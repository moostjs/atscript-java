package dev.atscript.astest;

import dev.atscript.AtJson;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.Matching;
import dev.atscript.db.ReadRules;
import dev.atscript.db.Rows;
import dev.atscript.db.Take;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.ActionInput;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

/** Endpoints that do something with the rows a query of a client finds in another table. */
final class Resolving {
  private Resolving() {}

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return raw == null ? Map.of() : (Map<String, Object>) raw;
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> rows(Object raw) {
    return (List<Map<String, Object>>) raw;
  }

  @Primary
  @RestController
  @RequestMapping("/db/resolve-issues")
  static class ResolveIssueController extends AtTableController<ResolveIssue> {
    private final Map<String, Integer> asked = new HashMap<>();
    private final Rows<ResolveIssue> issues;
    private final Rows<RqTicket> tickets;
    private final Rows<RqLink> links;

    ResolveIssueController(Database database) {
      super(ResolveIssue.TYPE, database);
      this.issues = Rows.of(ResolveIssue.TYPE, database);
      this.tickets = Rows.of(RqTicket.TYPE, database);
      this.links = Rows.of(RqLink.TYPE, database);
    }

    /** (for whoever reads this table, and it has no actions of its own) */
    @Override
    protected ReadRules rules() {
      String tag = Request.header("x-trace");
      if (tag != null) {
        asked.merge(tag, 1, Integer::sum);
      }
      if (Request.header("x-deny-read") != null) {
        throw Request.refusal(403, "no read grant");
      }
      return Rules.of(
          path -> !Request.names("x-hide", path) && !Request.names("x-read-hide", path),
          Rules.scope("team", "x-read-team"));
    }

    /** How often the rules were asked. (They are not told the filter of the client.) */
    @GetMapping("/trace/{tag}")
    List<Map<String, Object>> trace(@PathVariable("tag") String tag) {
      return java.util.Collections.nCopies(
          asked.getOrDefault(tag, 0), Map.of("tag", tag, "endpoint", "query", "filter", "not told"));
    }

    @PostMapping("/fixture/reset")
    Map<String, Object> reset(@RequestBody Map<String, Object> body) {
      links.removeMany(Map.of());
      issues.removeMany(Map.of());
      tickets.removeMany(Map.of());
      tickets.insertMany(rows(body.get("tickets")));
      issues.insertMany(rows(body.get("issues")));
      return Map.of("ok", true);
    }
  }

  @RestController
  @RequestMapping("/db/rq/{tenant}/issues")
  static class RqTenantIssueController extends AtTableController<ResolveIssue> {
    RqTenantIssueController(Database database) {
      super(ResolveIssue.TYPE, database);
    }

    private static String tenant() {
      Object variables =
          Request.current().getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
      Object tenant = object(variables).get("tenant");
      if (tenant == null) {
        throw Request.refusal(400, "tenant route param missing");
      }
      return (String) tenant;
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Map.of("team", tenant()));
    }

    @GetMapping("/self-resolve")
    Map<String, Object> resolve() {
      return Map.of(
          "tenant", tenant(), "rows", matching("", Matching.DEFAULT.select("team")));
    }
  }

  @RestController
  @RequestMapping("/db/rq-tickets")
  static class RqTicketController extends AtTableController<RqTicket> {
    private final Database database;
    private final ResolveIssueController all;
    private final RqTenantIssueController ofTenant;
    private final Rows<ResolveIssue> issues;
    private final Rows<RqLink> links;

    RqTicketController(
        Database database, ResolveIssueController all, RqTenantIssueController ofTenant) {
      super(RqTicket.TYPE, database);
      this.database = database;
      this.all = all;
      this.ofTenant = ofTenant;
      this.issues = Rows.of(ResolveIssue.TYPE, database);
      this.links = Rows.of(RqLink.TYPE, database);
    }

    private Map<String, Object> attach(long ticket, Map<String, Object> given) {
      Map<String, Object> query = new LinkedHashMap<>(given);
      query.values().removeIf(java.util.Objects::isNull);
      boolean dryRun = Boolean.TRUE.equals(query.remove("dryRun"));
      AtReadOnlyTableController<?> target =
          "tenant".equals(Request.header("x-target")) ? ofTenant : all;
      Matching options = Matching.DEFAULT.select("team");
      if (Request.json("x-scope") != null) {
        options = options.within(Request.json("x-scope"));
      }
      if (Request.header("x-cap") != null) {
        options = options.atMost(Integer.parseInt(Request.header("x-cap")));
      }
      Matching wanted = options;
      return database.transaction(
          () -> {
            if (Request.header("x-marker") != null) {
              issues.insert(
                  new HashMap<>(
                      Map.of(
                          "id", 900, "team", "marker", "status", "open", "title", "rqmarker note",
                          "secret", "m")));
            }
            List<Object> ids =
                target.matching(query, wanted).stream().map(row -> row.get("id")).toList();
            if (dryRun) {
              return Map.of("matched", ids.size(), "ids", ids);
            }
            links.insertMany(
                ids.stream()
                    .map(id -> Map.<String, Object>of("ticketId", ticket, "issueId", id))
                    .toList());
            if (Request.header("x-fail-after") != null) {
              throw Request.refusal(500, "fail after resolve");
            }
            return Map.of("attached", ids.size(), "ids", ids);
          });
    }

    @PostMapping("/actions/attach-matching")
    @ResponseStatus(HttpStatus.CREATED)
    @AtAction(value = "attachMatching", label = "Attach matching issues")
    Map<String, Object> attachMatching(@ActionId long id, @ActionInput RqAttachForm input) {
      return attach(id, input.query().toMap());
    }

    @PostMapping("/commands/attach-plain")
    Map<String, Object> attachPlain(@RequestBody Map<String, Object> body) {
      return attach(((Number) body.get("ticketId")).longValue(), object(body.get("query")));
    }

    @PostMapping("/commands/select-probe")
    Map<String, Object> select(@RequestBody Map<String, Object> body) {
      String[] fields = ((List<?>) body.get("select")).toArray(String[]::new);
      return Map.of("rows", all.matching(body.get("q"), Matching.DEFAULT.select(fields)));
    }

    @GetMapping("/links")
    List<RqLink> links() {
      return links.find(Map.of(), Take.ALL.by("id"));
    }
  }

  /** The same for tables that have no other endpoint of their own: the ids alone. */
  @RestController
  static class Ids {
    private final ApplicationContext beans;

    Ids(ApplicationContext beans) {
      this.beans = beans;
    }

    @PostMapping(value = "/db/{mount}/resolve", produces = MediaType.APPLICATION_JSON_VALUE)
    String resolve(@PathVariable("mount") String mount, @RequestBody Map<String, Object> body) {
      for (AtReadOnlyTableController<?> one :
          beans.getBeansOfType(AtReadOnlyTableController.class).values()) {
        RequestMapping path = one.getClass().getAnnotation(RequestMapping.class);
        if (path != null && path.value()[0].equals("/db/" + mount)) {
          return AtJson.write(
              Map.of(
                  "ids",
                  one.matching(body.get("q"), Matching.DEFAULT).stream()
                      .map(row -> row.get("id"))
                      .toList()));
        }
      }
      throw Request.refusal(404, "No table at " + mount);
    }
  }
}
