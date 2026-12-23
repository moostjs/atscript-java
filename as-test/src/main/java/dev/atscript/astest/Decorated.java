package dev.atscript.astest;

import dev.atscript.astest.models.*;
import dev.atscript.db.ActionRow;
import dev.atscript.db.Database;
import dev.atscript.db.TableAction.Level;
import dev.atscript.spring.AtClientAction;
import dev.atscript.spring.AtRefusal;
import dev.atscript.spring.AtTableController;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.context.annotation.Primary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Tables whose controller adds to the rows of a response. */
final class Decorated {
  private Decorated() {}

  @AtClientAction(
      value = "bulkShip", label = "Ship selected", level = Level.ROWS,
      post = "/db/dr-form-host/actions/ship", form = DrShipForm.class)
  @AtClientAction(value = "openNote", label = "Open", level = Level.ROW, navigate = "/notes/$1")
  @AtClientAction(
      value = "ship", label = "Ship", level = Level.ROW, post = "/db/dr-form-host/actions/ship",
      form = DrShipForm.class, fields = "status")
  @AtClientAction(
      value = "refund", label = "Refund", level = Level.ROW,
      post = "/db/dr-form-host/actions/refund", form = DrRefundForm.class)
  @Primary
  @RestController
  @RequestMapping("/db/dr-notes")
  static class DrNoteController extends AtTableController<DrNote> {
    private final List<Map<String, Object>> calls = new CopyOnWriteArrayList<>();

    DrNoteController(Database database) {
      super(DrNote.TYPE, database);
    }

    @AtRefusal("ship")
    String shipRefused(ActionRow row) {
      return "closed".equals(row.string("status")) ? "" : null;
    }

    @Override
    protected void decorateRows(List<Map<String, Object>> rows) {
      calls.add(Map.of("endpoint", Request.endpoint(), "rows", rows.size()));
      for (Map<String, Object> row : rows) {
        row.put("$endpoint", Request.endpoint());
        row.put("$seenActions", row.get("$actions"));
        row.put("$sawStatus", row.containsKey("status"));
        row.put(
            "$band",
            row.get("score") instanceof Number score
                ? score.doubleValue() >= 50 ? "high" : "low"
                : null);
      }
    }

    @GetMapping("/decorate-capture")
    Map<String, Object> captured() {
      return Map.of("calls", calls);
    }

    @PostMapping("/decorate-capture/reset")
    Map<String, Object> reset() {
      calls.clear();
      return Map.of("calls", 0);
    }
  }

  @RestController
  @RequestMapping("/db/dr-geo-listings")
  static class DrGeoListingController extends AtTableController<GeoListing> {
    DrGeoListingController(Database database) {
      super(GeoListing.TYPE, database);
    }

    @Override
    protected void decorateRows(List<Map<String, Object>> rows) {
      for (Map<String, Object> row : rows) {
        row.put("$endpoint", Request.endpoint());
        row.put(
            "$km",
            row.get("$distance") instanceof Number metres
                ? Math.round(metres.doubleValue()) / 1000.0
                : null);
      }
    }
  }

  @RestController
  @RequestMapping("/db/dr-declared-geo")
  static class DrDeclaredGeoController extends AtTableController<GeoListing> {
    DrDeclaredGeoController(Database database) {
      super(GeoListing.TYPE, database);
    }

    @Override
    protected void decorateRows(List<Map<String, Object>> rows) {
      rows.forEach(row -> row.put("$label", row.get("title") + "!"));
    }
  }
}
