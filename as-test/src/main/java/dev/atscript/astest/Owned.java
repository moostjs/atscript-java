package dev.atscript.astest;

import static dev.atscript.astest.Fixtures.json;
import static dev.atscript.astest.Fixtures.parse;

import dev.atscript.AtModel;
import dev.atscript.AtType;
import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.RequestException;
import dev.atscript.db.Rows;
import dev.atscript.db.Rows.Changed;
import dev.atscript.db.Tables;
import dev.atscript.spring.ActionId;
import dev.atscript.spring.AtAction;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose rows belong to tenants: requests and code of the server for one of them, or for all. */
final class Owned {
  private Owned() {}

  /** The tenant of the request, read as from a session. */
  private static String tenant() {
    String id = Request.header("x-tenant");
    if (id == null) {
      throw Request.refusal(401, "Unauthorized");
    }
    return id;
  }

  @RestController
  @RequestMapping("/db/ow-invoices")
  static class OwInvoicesController extends AtTableController<OwInvoice> {
    private final Rows<OwInvoice> invoices;

    OwInvoicesController(Database database) {
      super(OwInvoice.TYPE, database);
      this.invoices = Rows.of(OwInvoice.TYPE, database());
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }

    @PostMapping("/actions/pay")
    @AtAction(value = "pay", label = "Pay")
    Map<String, Object> pay(@ActionId List<Long> ids) {
      ids.forEach(id -> invoices.update(Map.of("id", id, "state", "paid")));
      return Map.of("paid", ids);
    }
  }

  @RestController
  @RequestMapping("/db/ow-customers")
  static class OwCustomersController extends AtTableController<OwCustomer> {
    OwCustomersController(Database database) {
      super(OwCustomer.TYPE, database);
    }

    /** By the name of its field; a request may ask for a wrong one. */
    @Override
    protected Object rowOwner() {
      String field = Request.header("x-owner-field");
      return Map.of(field == null ? "tenantId" : field, tenant());
    }
  }

  @RestController
  @RequestMapping("/db/ow-open")
  static class OwOpenController extends AtReadOnlyTableController<OwOpen> {
    OwOpenController(Database database) {
      super(OwOpen.TYPE, database);
    }

    @Override
    protected Object rowOwner() {
      return tenant();
    }
  }

  /** The operator of the app sees the rows of all. */
  @RestController
  @RequestMapping("/db/ow-operator")
  static class OwOperatorController extends AtTableController<OwInvoice> {
    OwOperatorController(Database database) {
      super(OwInvoice.TYPE, database);
    }

    @Override
    protected Object rowOwner() {
      return ALL_OWNERS;
    }
  }

  /** The server's code, and the rows of the suite. */
  @RestController
  @RequestMapping("/db/ow-probes")
  static class OwProbesController {
    private final Database database;
    private final Map<String, Supplier<Object>> cases = new HashMap<>();

    OwProbesController(Database database) {
      this.database = database;
      reads();
      writes();
      related();
    }

    private static Map<String, Object> by(String field, Object value) {
      return Map.of(field, value);
    }

    private Database of(Object tenant) {
      Map<String, Object> owner = new HashMap<>();
      owner.put("tenantId", tenant);
      return database.of(owner);
    }

    private static <T extends AtModel> Rows<T> rows(AtType<T> type, Database database) {
      return Rows.of(type, database);
    }

    private Rows<OwInvoice> invoices(String tenant) {
      return rows(OwInvoice.TYPE, of(tenant));
    }

    private Rows<OwInvoice> all() {
      return rows(OwInvoice.TYPE, database.ofAll());
    }

    /** What a client gets: as rows read by code have no related ones and no totals. */
    private static Object query(
        AtType<?> type, Database database, Map<String, Object> filter, Map<String, Object> controls) {
      return new Tables(database).query(Fixtures.table(type), filter, controls);
    }

    private static List<Object> with(String relation) {
      return List.of(Map.of("name", relation, "filter", Map.of(), "controls", Map.of()));
    }

    private static List<Object> ids(Object rows) {
      return ((List<?>) rows).stream().map(row -> (Object) ((Map<?, ?>) row).get("id")).toList();
    }

    private static List<Object> ids(AtType<?> type, Database database, Map<String, Object> filter) {
      return ids(query(type, database, filter, by("$sort", by("id", 1))));
    }

    private static Map<String, Object> matched(Changed changed) {
      return Map.of("matchedCount", changed.matched());
    }

    private void reads() {
      cases.put("unnamedRead", () -> rows(OwInvoice.TYPE, database).find(Map.of()));
      cases.put("noOwner", () -> rows(OwInvoice.TYPE, of(null)).count(Map.of()));
      cases.put("emptyOwner", () -> invoices("").count(Map.of()));
      cases.put("blankOwner", () -> invoices("a ").count(Map.of()));
      cases.put("queryOwner", () -> rows(OwInvoice.TYPE, of(by("$ne", ""))).count(Map.of()));
      cases.put("read", () -> ids(OwInvoice.TYPE, of("a"), Map.of()));
      cases.put(
          "readOther",
          () ->
              ids(
                  OwInvoice.TYPE,
                  of("a"),
                  by("$or", List.of(by("tenantId", "b"), by("number", 2)))));
      cases.put("count", () -> invoices("a").count(Map.of()));
      cases.put(
          "page",
          () ->
              List.of(
                  ids(
                      query(
                          OwInvoice.TYPE,
                          of("a"),
                          Map.of(),
                          Map.of("$sort", by("id", 1), "$limit", 1))),
                  invoices("a").count(Map.of())));
      cases.put("sum", () -> sum(of("a")));
      cases.put("otherCase", () -> invoices("A").count(Map.of()));
      cases.put("all", () -> ids(OwInvoice.TYPE, database.ofAll(), Map.of()));
      cases.put("view", () -> ids(OwOpen.TYPE, of("b"), Map.of()));
      cases.put("mixedView", () -> rows(OwMixed.TYPE, of("a")).count(Map.of()));
      cases.put("mixedViewAll", () -> rows(OwMixed.TYPE, database.ofAll()).count(Map.of()));
    }

    private static Object sum(Database database) {
      Map<String, Object> total = Map.of("$fn", "sum", "$field", "amount", "$as", "total");
      Object found =
          query(OwInvoice.TYPE, database, Map.of(), by("$select", List.of(total)));
      return ((Number) ((Map<?, ?>) ((List<?>) found).get(0)).get("total")).longValue();
    }

    private void writes() {
      cases.put("unnamedWrite", () -> rows(OwInvoice.TYPE, database).removeMany(Map.of()));
      cases.put("insert", this::insert);
      cases.put("insertOther", () -> invoices("a").insert(invoice(51, "b", 51, null, "n", 1)));
      cases.put(
          "updateOther", () -> matched(invoices("a").update(Map.of("id", 11, "state", "x"))));
      cases.put(
          "replaceOther",
          () ->
              new Tables(of("a"))
                  .replace(
                      Fixtures.table(OwInvoice.TYPE), invoice(11, null, 9, null, "x", 1)));
      cases.put(
          "deleteOther", () -> Map.of("deletedCount", invoices("a").removeMany(by("id", 11))));
      cases.put(
          "updateAll", () -> matched(invoices("a").updateMany(Map.of(), by("state", "open"))));
      cases.put("moveRow", () -> matched(invoices("a").update(Map.of("id", 1, "tenantId", "b"))));
      cases.put("moveRowAsAll", () -> matched(all().update(Map.of("id", 1, "tenantId", "b"))));
      cases.put("linkOther", () -> matched(invoices("a").update(Map.of("id", 1, "customerId", 20))));
      cases.put("linkNone", () -> matched(invoices("a").update(Map.of("id", 1, "customerId", 999))));
    }

    /** The owner of a new row and of its new lines, and how many of these are left without it. */
    private Object insert() {
      Map<String, Object> row = invoice(50, null, 50, null, "new", 1);
      row.put("lines", List.of(Map.of("id", 501, "text", "x")));
      new Tables(of("a")).insert(Fixtures.table(OwInvoice.TYPE), row);
      Map<?, ?> stored =
          (Map<?, ?>)
              ((List<?>)
                      query(
                          OwInvoice.TYPE,
                          database.ofAll(),
                          by("id", 50),
                          by("$with", with("lines"))))
                  .get(0);
      invoices("a").removeMany(by("id", 50));
      return List.of(
          stored.get("tenantId"),
          ((List<?>) stored.get("lines"))
              .stream().map(line -> ((Map<?, ?>) line).get("tenantId")).toList(),
          rows(OwLine.TYPE, of("a")).count(by("id", 501)));
    }

    private void related() {
      cases.put(
          "withCustomer",
          () ->
              ((List<?>)
                      query(
                          OwInvoice.TYPE,
                          of("a"),
                          Map.of(),
                          Map.of(
                              "$sort", by("id", 1), "$with", with("customer"))))
                  .stream()
                      .map(row -> (Map<?, ?>) row)
                      .map(
                          row ->
                              Arrays.asList(
                                  row.get("id"),
                                  row.get("customer") instanceof Map<?, ?> customer
                                      ? customer.get("name")
                                      : null))
                      .toList());
      cases.put(
          "some",
          () ->
              // (no annotation lets clients ask that)
              ids(
                  new Tables(of("a"))
                      .find(
                          Fixtures.table(OwInvoice.TYPE),
                          by("customer", by("$some", by("name", "Bea"))),
                          by("id", 1))));
      cases.put(
          "space",
          () -> {
            Object found =
                query(
                    OwTenant.TYPE,
                    of("a"),
                    by("id", "a"),
                    by("$with", with("invoices")));
            return ids(((Map<?, ?>) ((List<?>) found).get(0)).get("invoices")).stream()
                .sorted()
                .toList();
          });
      cases.put(
          "spaceOtherField",
          () -> rows(OwInvoice.TYPE, database.of(by("customerId", 1))).count(Map.of()));
    }

    private static Map<String, Object> invoice(
        int id, String tenant, int number, Integer customer, String state, int amount) {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", id);
      if (tenant != null) {
        row.put("tenantId", tenant);
      }
      row.put("number", number);
      if (customer != null) {
        row.put("customerId", customer);
      }
      row.put("state", state);
      row.put("amount", amount);
      return row;
    }

    @PostMapping("/seed")
    ResponseEntity<byte[]> seed() {
      Database everybody = database.ofAll();
      rows(OwLine.TYPE, everybody).removeMany(Map.of());
      all().removeMany(Map.of());
      Rows<OwCustomer> customers = rows(OwCustomer.TYPE, everybody);
      customers.removeMany(Map.of());
      Rows<OwTenant> tenants = rows(OwTenant.TYPE, database);
      tenants.removeMany(Map.of());
      tenants.insertMany(
          List.of(Map.of("id", "a", "name", "Tenant a"), Map.of("id", "b", "name", "Tenant b")));
      customers.insertMany(
          List.of(
              Map.of("id", 10, "tenantId", "a", "name", "Ada"),
              Map.of("id", 20, "tenantId", "b", "name", "Bea")));
      all()
          .insertMany(
              List.of(
                  invoice(1, "a", 1, 10, "open", 10),
                  invoice(2, "a", 2, null, "open", 20),
                  invoice(3, "a", 3, 20, "open", 30),
                  invoice(11, "b", 1, 20, "open", 1000),
                  invoice(12, "b", 2, null, "sent", 2000)));
      return json("ok");
    }

    /** What each case gives: its value, or the code of its error and the path. */
    @PostMapping("/run")
    ResponseEntity<byte[]> run(@RequestBody byte[] names) {
      Map<String, Object> out = new LinkedHashMap<>();
      for (Object name : (List<?>) parse(names)) {
        out.put((String) name, outcome(cases.get(name)));
      }
      return json(out);
    }

    private static Object outcome(Supplier<Object> run) {
      try {
        return run.get();
      } catch (RequestException e) {
        Object code = e.body().get("code");
        Object path = ((Map<?, ?>) ((List<?>) e.body().get("errors")).get(0)).get("path");
        return "".equals(path) ? code : code + " " + path;
      }
    }
  }
}
