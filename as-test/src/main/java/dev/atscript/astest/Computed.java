package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.Database;
import dev.atscript.db.ReadRules;
import dev.atscript.spring.AtReadOnlyTableController;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Views with fields the application computes. */
final class Computed {
  private Computed() {}

  @RestController
  @RequestMapping("/db/af-place-rows")
  static class AfPlaceRowController extends AtReadOnlyTableController<AfPlaceRow> {
    AfPlaceRowController(Database database) {
      super(AfPlaceRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      if (fields.contains("place")) {
        rows.forEach(row -> row.put("place", at(row, "info.addr.city") + "/" + at(row, "info.addr.zip")));
      }
    }
  }

  @RestController
  @RequestMapping("/db/af-doc-rows")
  static class AfDocRowController extends AtReadOnlyTableController<AfDocRow> {
    AfDocRowController(Database database) {
      super(AfDocRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      docs(rows, fields);
    }
  }

  @RestController
  @RequestMapping("/db/af-doc-parent-rows")
  static class AfDocParentRowController extends AtReadOnlyTableController<AfDocParentRow> {
    AfDocParentRowController(Database database) {
      super(AfDocParentRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      docs(rows, fields);
    }
  }

  @RestController
  @RequestMapping("/db/mr-item-rows")
  static class MrItemRowController extends AtTableController<MrItemRow> {
    MrItemRowController(Database database) {
      super(MrItemRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      lower(rows, fields, "titleKey", "title");
    }
  }

  @RestController
  @RequestMapping("/db/mr-item-lite")
  static class MrItemLiteController extends AtTableController<MrItemLite> {
    MrItemLiteController(Database database) {
      super(MrItemLite.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      lower(rows, fields, "titleKey", "title");
    }
  }

  @RestController
  @RequestMapping("/db/wv-ticket-rows")
  static class WvTicketRowController extends AtTableController<WvTicketRow> {
    WvTicketRowController(Database database) {
      super(WvTicketRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      lower(rows, fields, "codeKey", "code");
    }

    @Override
    protected ReadRules rules() {
      return Rules.of(Rules.scope("ownerName", "x-owner"));
    }

    @Override
    protected boolean returnsStored() {
      return true;
    }
  }

  @RestController
  @RequestMapping("/db/wv-ticket-lite")
  static class WvTicketLiteController extends AtTableController<WvTicketLite> {
    WvTicketLiteController(Database database) {
      super(WvTicketLite.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      lower(rows, fields, "codeKey", "code");
    }

    @Override
    protected boolean returnsStored() {
      return true;
    }
  }

  @RestController
  @RequestMapping("/db/dr-declared")
  static class DrDeclaredController extends AtReadOnlyTableController<DrNoteRow> {
    DrDeclaredController(Database database) {
      super(DrNoteRow.TYPE, database);
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      // (only the fields the model has are taken from here)
      Request.current().setAttribute("asked", fields.stream().sorted().toList());
      for (Map<String, Object> row : rows) {
        if (fields.contains("band")) {
          row.put("band", ((Number) row.get("score")).doubleValue() >= 50 ? "high" : "low");
        }
        if (fields.contains("titleLen")) {
          row.put("titleLen", ((String) row.get("title")).length());
        }
        if (fields.contains("statusUpper")) {
          row.put("statusUpper", ((String) row.get("status")).toUpperCase(Locale.ROOT));
        }
      }
    }

    @Override
    protected void decorateRows(List<Map<String, Object>> rows) {
      for (Map<String, Object> row : rows) {
        row.put("$endpoint", Request.endpoint());
        row.put("$hostFields", Request.current().getAttribute("asked"));
      }
    }

    @Override
    protected ReadRules rules() {
      return Rules.of();
    }
  }

  private static Object at(Map<String, Object> row, String path) {
    Object value = row;
    for (String name : path.split("\\.")) {
      value = value instanceof Map<?, ?> object ? object.get(name) : null;
    }
    return value;
  }

  private static void lower(
      List<Map<String, Object>> rows, Set<String> fields, String field, String of) {
    if (fields.contains(field)) {
      rows.forEach(row -> row.put(field, ((String) row.get(of)).toLowerCase(Locale.ROOT)));
    }
  }

  private static void docs(List<Map<String, Object>> rows, Set<String> fields) {
    for (Map<String, Object> row : rows) {
      if (fields.contains("sealed")) {
        row.put("sealed", at(row, "secret.hash") + "/" + at(row, "secret.salt"));
      }
      if (fields.contains("lines")) {
        List<?> items = row.get("items") instanceof List<?> list ? list : List.of();
        row.put(
            "lines",
            items.stream()
                .map(item -> ((Map<?, ?>) item).get("sku") + "x" + ((Map<?, ?>) item).get("qty"))
                .collect(Collectors.joining(",")));
      }
      if (fields.contains("mail")) {
        row.put("mail", at(row, "contact.email"));
      }
    }
  }

  /** {@code x-only}: the fields the caller may see. */
  private static ReadRules only() {
    List<String> fields = Request.list("x-only");
    return Rules.of(path -> fields.isEmpty() || fields.contains(path));
  }

  @RestController
  @RequestMapping("/db/dr-status-rows")
  static class DrStatusRowController extends AtReadOnlyTableController<DrStatusRow> {
    DrStatusRowController(Database database) {
      super(DrStatusRow.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return only();
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      rows.forEach(row -> row.put("statusText", "Status " + row.get("status")));
    }
  }

  @RestController
  @RequestMapping("/db/dr-status-totals")
  static class DrStatusTotalController extends AtReadOnlyTableController<DrStatusTotal> {
    DrStatusTotalController(Database database) {
      super(DrStatusTotal.TYPE, database);
    }

    @Override
    protected ReadRules rules() {
      return only();
    }

    @Override
    protected void computeHost(List<Map<String, Object>> rows, Set<String> fields) {
      rows.forEach(row -> row.put("statusText", "Status " + row.get("status")));
    }
  }
}
