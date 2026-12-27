package dev.atscript.astest;

import static dev.atscript.astest.Fixtures.json;
import static dev.atscript.astest.Fixtures.parse;
import static dev.atscript.astest.Fixtures.table;

import dev.atscript.AtJson;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.AtTable;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Sql;
import dev.atscript.db.Tables;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** What the tests ask of the server beside its tables: to clean up, and to put things in place. */
@RestController
class Probes {
  private static final Map<String, AtType<?>> TABLES =
      Map.ofEntries(
          Map.entry("tasks", Task.TYPE),
          Map.entry("tags", Tag.TYPE),
          Map.entry("versioned_tasks", VersionedTask.TYPE),
          Map.entry("widgets", Widget.TYPE),
          Map.entry("products", Product.TYPE),
          Map.entry("sealed_notes", SealedNote.TYPE),
          Map.entry("projects", Project.TYPE),
          Map.entry("json_docs", JsonDoc.TYPE),
          Map.entry("bucket_tickets", BucketTicket.TYPE),
          Map.entry("chart_sales", ChartSale.TYPE),
          Map.entry("calendar_days", CalendarDay.TYPE),
          Map.entry("geo_listings", GeoListing.TYPE),
          Map.entry("ae_lines", AeLine.TYPE),
          Map.entry("ae_strict", AeStrict.TYPE),
          Map.entry("fl_issues", FlIssue.TYPE),
          Map.entry("op_limits", OpLimit.TYPE),
          Map.entry("off_buyers", OffBuyer.TYPE),
          Map.entry("off_groups", OffGroup.TYPE),
          Map.entry("off_orders", OffOrder.TYPE),
          Map.entry("off_parts", OffPart.TYPE),
          Map.entry("em_items", EmItem.TYPE),
          Map.entry("em_projects", EmProject.TYPE),
          Map.entry("vh_items", VhItem.TYPE),
          Map.entry("vh_strict", VhStrict.TYPE),
          Map.entry("vh_manual", VhManual.TYPE),
          Map.entry("af_events", AfEvent.TYPE),
          Map.entry("af_places", AfPlace.TYPE),
          Map.entry("af_docs", AfDoc.TYPE),
          Map.entry("al_orders", AlOrder.TYPE),
          Map.entry("al_customers", AlCustomer.TYPE),
          Map.entry("al_tickets", AlTicket.TYPE),
          Map.entry("ic_items", IcItem.TYPE),
          Map.entry("ic_autos", IcAuto.TYPE),
          Map.entry("ic_pairs", IcPair.TYPE),
          Map.entry("ic_prices", IcPrice.TYPE),
          Map.entry("ic_owners", IcOwner.TYPE),
          Map.entry("ic_children", IcChild.TYPE),
          Map.entry("sc_owners", ScOwner.TYPE),
          Map.entry("sc_items", ScItem.TYPE),
          Map.entry("sc_labels", ScLabel.TYPE),
          Map.entry("sc_owner_labels", ScOwnerLabel.TYPE),
          Map.entry("sc_spots", ScSpot.TYPE),
          Map.entry("sc_slugs", ScSlug.TYPE),
          Map.entry("sc_accounts", ScAccount.TYPE),
          Map.entry("sc_tickets", ScTicket.TYPE),
          Map.entry("sc_jobs", ScJob.TYPE),
          Map.entry("sc_job_lines", ScJobLine.TYPE),
          Map.entry("sc_handles", ScHandle.TYPE),
          Map.entry("sc_badges", ScBadge.TYPE),
          Map.entry("fl_issue_log", FlIssueLog.TYPE),
          Map.entry("al_order_tiers", AlOrderTier.TYPE),
          Map.entry("rf_teams", RfTeam.TYPE),
          Map.entry("rf_tickets", RfTicket.TYPE),
          Map.entry("rf_issues", RfIssue.TYPE),
          Map.entry("rf_labels", RfLabel.TYPE),
          Map.entry("rf_ticket_labels", RfTicketLabel.TYPE),
          Map.entry("rf_boards", RfBoard.TYPE),
          Map.entry("rf_cards", RfCard.TYPE),
          Map.entry("rf_notes", RfNote.TYPE),
          Map.entry("rf_tags", RfTag.TYPE),
          Map.entry("rf_tag_uses", RfTagUse.TYPE),
          Map.entry("dc_orders", DcOrder.TYPE));

  /** Those only one kind of database has. */
  static final Map<String, AtType<?>> MORE = new ConcurrentHashMap<>();

  private final Tables tables;
  private final Database database;

  /** Null on MongoDB. */
  private final JdbcClient jdbc;

  Probes(Database database, ObjectProvider<JdbcClient> jdbc) {
    this.tables = new Tables(database);
    this.database = database;
    this.jdbc = jdbc.getIfAvailable();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> object(Object raw) {
    return raw == null ? Map.of() : (Map<String, Object>) raw;
  }

  static AtType<?> named(Object name) {
    AtType<?> type = TABLES.getOrDefault(String.valueOf(name), MORE.get(String.valueOf(name)));
    if (type == null) {
      throw Request.refusal(400, "Unknown table \"" + name + "\"");
    }
    return type;
  }

  @PostMapping({"/db/probes/sdk/delete-where", "/db/sc-probes/cleanup"})
  ResponseEntity<byte[]> delete(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    Map<String, Object> filter = object(body.get("filter"));
    AtType<?> type = named(body.get("table"));
    if (filter.isEmpty() && !Boolean.TRUE.equals(body.get("all"))) {
      throw Request.refusal(400, "Cleanup filter must be a non-empty object");
    }
    return json(Map.of("deletedCount", tables.delete(table(type), filter)));
  }

  @GetMapping("/db/probes/tx-support")
  Map<String, Object> transactions() {
    String name = "tx-probe-" + System.nanoTime();
    try {
      tables.transaction(
          () -> {
            tables.insert(table(Tag.TYPE), Map.of("name", name));
            throw new IllegalStateException("taken back");
          });
    } catch (IllegalStateException e) {
      // (as asked)
    }
    return Map.of(
        "supportsTransactions", tables.count(table(Tag.TYPE), Map.of("name", name)) == 0);
  }

  @PostMapping("/db/ic-probes/wipe")
  Map<String, Object> wipe(@RequestBody byte[] raw) {
    ((List<?>) object(parse(raw)).get("tables"))
        .forEach(name -> tables.delete(table(named(name)), Map.of()));
    return Map.of("ok", true);
  }

  @PostMapping("/db/ic-probes/count-items")
  Map<String, Object> items() {
    return Map.of("count", tables.count(table(IcItem.TYPE), Map.of()));
  }

  @PostMapping("/db/ic-probes/tx-ignore-then-write")
  ResponseEntity<byte[]> ignoreThenWrite(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    return json(
        tables.transaction(
            () -> {
              Map<String, Object> out =
                  tables.insertNew(table(IcItem.TYPE), body.get("batch"));
              tables.insert(table(IcItem.TYPE), body.get("after"));
              return out;
            }));
  }

  /** (one after the other: a transaction is that of a thread) */
  @PostMapping("/db/ic-probes/tx-ignore-in-parallel")
  Map<String, Object> ignoreAndWrite(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    List<Map<String, Object>> prices =
        ((List<?>) body.get("prices"))
            .stream().map(price -> Map.of("price", price, "label", "batch")).toList();
    tables.transaction(
        () -> {
          tables.insertNew(table(IcPrice.TYPE), prices);
          return tables.insert(table(IcItem.TYPE), body.get("items"));
        });
    return Map.of("prices", tables.count(table(IcPrice.TYPE), Map.of()));
  }

  /** What a query of the server answers, or how it is refused. */
  @PostMapping("/db/probes/sdk/aggregate")
  @ResponseStatus(HttpStatus.CREATED)
  byte[] aggregate(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    return attempt(
            () ->
                tables.query(
                    table(named(body.get("table"))), object(body.get("filter")),
                    object(body.get("controls"))))
        .getBody();
  }

  @PostMapping("/db/rf-probes/find")
  ResponseEntity<byte[]> find(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    AtTable table = table(named(body.get("table")));
    Map<String, Object> filter = object(body.get("filter"));
    Map<String, Object> controls = object(body.get("controls"));
    return attempt(
        () ->
            Boolean.TRUE.equals(body.get("count"))
                ? tables.count(table, filter)
                : Set.of("$sort").containsAll(controls.keySet())
                    ? tables.find(table, filter, controls)
                    : tables.query(table, filter, controls));
  }

  @PostMapping("/db/vx-records/update-one")
  ResponseEntity<byte[]> updateOne(@RequestBody byte[] raw) {
    return json(tables.update(table(VxRecord.TYPE), object(parse(raw))));
  }

  @PostMapping("/db/rf-probes/delete-many")
  ResponseEntity<byte[]> deleteMany(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    return attempt(
        () ->
            Map.of(
                "deletedCount",
                tables.delete(table(named(body.get("table"))), object(body.get("filter")))));
  }

  private static ResponseEntity<byte[]> attempt(Supplier<Object> work) {
    try {
      return json(Map.of("result", work.get()));
    } catch (RequestException e) {
      return json(Map.of("error", e.body()));
    }
  }

  @PostMapping("/db/hp/tickets/fixture/reset")
  Map<String, Object> tickets(@RequestBody byte[] raw) {
    tables.delete(table(HpTicket.TYPE), Map.of());
    tables.insertAll(table(HpTicket.TYPE), object(parse(raw)).get("rows"));
    return Map.of("ok", true);
  }

  @PostMapping("/db/dv-probes/reset")
  Map<String, Object> issues(@RequestBody byte[] raw) {
    Map<String, Object> body = object(parse(raw));
    for (AtType<?> type : List.of(DvLine.TYPE, DvIssue.TYPE, DvTicket.TYPE)) {
      tables.delete(table(type), Map.of());
    }
    tables.insertAll(table(DvTicket.TYPE), body.get("tickets"));
    tables.insertAll(table(DvIssue.TYPE), body.get("issues"));
    tables.insertAll(table(DvLine.TYPE), body.get("lines"));
    return Map.of("ok", true);
  }

  /** (rows no client could write: past the validator) */
  @PostMapping({"/db/jx-raw/insert", "/db/vp-items/raw-insert"})
  Map<String, Object> raw(@RequestBody byte[] raw) {
    String name = Request.current().getRequestURI().contains("jx-raw") ? "jx_docs" : "vp_items";
    List<?> rows = (List<?>) parse(raw);
    for (Object row : rows) {
      if (tables.documents()) {
        tables.insertRaw(name, object(row));
        continue;
      }
      List<String> names = new ArrayList<>();
      List<Object> values = new ArrayList<>();
      object(row)
          .forEach(
              (column, value) -> {
                names.add("\"" + column + "\"");
                values.add(
                    value instanceof Map || value instanceof List ? AtJson.write(value) : value);
              });
      String columns = String.join(", ", names);
      String marks = String.join(", ", Collections.nCopies(values.size(), "?"));
      database.update(
          new Sql("INSERT INTO " + name + " (" + columns + ") VALUES (" + marks + ")", values));
    }
    return Map.of("inserted", rows.size());
  }

  // ── Relational filters ────────────────────────────────────────────────────

  private static Map<String, Object> row(Object... pairs) {
    Map<String, Object> out = new LinkedHashMap<>();
    for (int i = 0; i < pairs.length; i += 2) {
      if (pairs[i + 1] != null) {
        out.put((String) pairs[i], pairs[i + 1]);
      }
    }
    return out;
  }

  private static Map<String, Object> ticket(
      String key, String team, String status, String parent, String title, Double at) {
    return row(
        "key", key, "teamId", team, "status", status, "parentKey", parent, "title", title,
        "location", at == null ? null : List.of(at, 0));
  }

  private static Map<String, Object> issue(int id, String title, String ticket) {
    return row("id", id, "title", title, "ticketKey", ticket, "plainKey", ticket);
  }

  /** (for the tests about roles, of which this app has none: others of the suite wait for it) */
  @PostMapping("/db/kr-fixture/reset")
  Map<String, Object> documents() {
    tables.delete(table(KrDoc.TYPE), Map.of());
    tables.delete(table(KrUser.TYPE), Map.of());
    return Map.of("ok", true);
  }

  @PostMapping("/db/rf-probes/reset")
  Map<String, Object> relations() {
    for (AtType<?> type :
        List.of(
            RfTagUse.TYPE, RfTag.TYPE, RfNote.TYPE, RfTicketLabel.TYPE, RfIssue.TYPE, RfCard.TYPE,
            RfBoard.TYPE, RfLabel.TYPE)) {
      tables.delete(table(type), Map.of());
    }
    Rows.of(RfTicket.TYPE, database).updateMany(Map.of(), row("parentKey", null));
    tables.delete(table(RfTicket.TYPE), Map.of());
    tables.delete(table(RfTeam.TYPE), Map.of());
    tables.insert(
        table(RfTeam.TYPE),
        List.of(
            row("id", "t1", "name", "Core"), row("id", "t2", "name", "Ops"),
            row("id", "t3", "name", "Secret"), row("id", "t4", "name", "Idle")));
    Map<String, Object> first = ticket("K1", "t1", "open", null, "Login crash", 0.01);
    first.putAll(Map.of("note", "n1", "secretCode", "s1"));
    for (Map<String, Object> one :
        List.of(
            first,
            ticket("K2", "t1", "closed", "K1", "Billing export", 0.02),
            ticket("K3", "t2", "open", "K2", "Crash on save", 0.05),
            ticket("K4", "t2", "closed", null, "Docs typo", null),
            ticket("K5", "t3", "open", null, "Vault crash", 0.03),
            ticket("K6", null, "open", "K3", "Orphan cleanup", null),
            ticket("K7", "t1", "open", "K5", "Slow search", 0.04),
            ticket("K8", "t4", "closed", "K7", "Export timeout", null))) {
      tables.insert(table(RfTicket.TYPE), one);
    }
    tables.insert(
        table(RfIssue.TYPE),
        List.of(
            issue(1, "App crash on start", "K1"), issue(2, "Typo in footer", "K1"),
            issue(3, "Crash when saving", "K3"), issue(4, "Slow page", "K2"),
            issue(5, "Wrong total", "K2"), issue(6, "Vault crash log", "K5"),
            issue(7, "Search timeout", "K7"), issue(8, "Orphan issue A", null),
            issue(9, "Orphan issue B", null), issue(10, "Cleanup script", "K6")));
    tables.insert(
        table(RfLabel.TYPE),
        List.of(
            row("id", 1, "name", "bug"), row("id", 2, "name", "feature"),
            row("id", 3, "name", "hidden"), row("id", 4, "name", "urgent")));
    Object[][] links = {
      {"K1", 1, true}, {"K1", 4, false}, {"K2", 2, true}, {"K3", 1, false}, {"K3", 3, true},
      {"K5", 3, true}, {"K7", 4, true}, {"K6", 1, null}
    };
    for (int i = 0; i < links.length; i++) {
      tables.insert(
          table(RfTicketLabel.TYPE),
          row("id", i + 1, "ticketKey", links[i][0], "labelId", links[i][1], "pinned", links[i][2]));
    }
    tables.insert(
        table(RfBoard.TYPE),
        List.of(
            row("org", "o1", "code", "b1", "title", "Alpha"),
            row("org", "o1", "code", "b2", "title", "Beta"),
            row("org", "o2", "code", "b1", "title", "Gamma")));
    tables.insert(
        table(RfCard.TYPE),
        List.of(
            row("id", 1, "label", "c1", "boardOrg", "o1", "boardCode", "b1"),
            row("id", 2, "label", "c2", "boardOrg", "o1", "boardCode", "b2"),
            row("id", 3, "label", "c3", "boardOrg", "o2", "boardCode", "b1"),
            row("id", 4, "label", "c4", "boardOrg", "o1"), row("id", 5, "label", "c5")));
    tables.insert(
        table(RfNote.TYPE),
        List.of(
            row("id", 1, "body", "n-open", "ticketKey", "K1"),
            row("id", 2, "body", "n-closed", "ticketKey", "K2"), row("id", 3, "body", "n-none"),
            row("id", 4, "body", "n-vault", "ticketKey", "K5")));
    tables.insert(
        table(RfTag.TYPE),
        List.of(
            row("code", "red", "title", "Red"), row("code", "blue", "title", "Blue"),
            row("code", "green", "title", "Green")));
    tables.insert(
        table(RfTagUse.TYPE),
        List.of(
            row("id", 1, "note", "u1", "tagCode", "red"),
            row("id", 2, "note", "u2", "tagCode", "red"),
            row("id", 3, "note", "u3", "tagCode", "blue")));
    return Map.of("errors", List.of());
  }

  // ── The stored row ────────────────────────────────────────────────────────

  @GetMapping("/db/versioned-renamed-tasks/raw/{id}")
  Map<String, Object> stored(@PathVariable("id") long id) {
    if (tables.documents()) {
      return tables.raw("versioned_renamed_tasks", id);
    }
    return jdbc.sql("SELECT * FROM versioned_renamed_tasks WHERE id = ?").param(id).query().singleRow();
  }

  /** (past the encryption) */
  @PostMapping("/db/secret-docs/probe/store-token")
  Map<String, Object> token(@RequestBody Map<String, Object> body) {
    if (tables.documents()) {
      tables.setRaw("secret_docs", body.get("id"), "apiToken", body.get("value"));
    } else {
      database.update(
          new Sql(
              "UPDATE secret_docs SET \"apiToken\" = ? WHERE id = ?",
              List.of(body.get("value"), body.get("id"))));
    }
    return Map.of("ok", true);
  }

  @GetMapping("/db/rf-probes/index-ops/{table}")
  Map<String, Object> indexUses(@PathVariable("table") String table) {
    return tables.indexUses(table);
  }
}
